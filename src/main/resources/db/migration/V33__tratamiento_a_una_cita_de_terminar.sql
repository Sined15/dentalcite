-- V33__tratamiento_a_una_cita_de_terminar.sql
-- Un tratamiento a una cita de completarse, para demostrarlo con Rosa Delgado:
-- un plan de ortodoncia de cuatro sesiones con tres citas ya atendidas por Perez
-- que las ocupan, y una cuarta ya terminada que queda por cerrar. Al marcarla
-- como atendida el plan queda con todas sus sesiones.
--
-- Las fechas son fijas, como en el resto de este recorrido. Sus demas citas no se
-- tocan. Si ya tuviera un plan activo de ortodoncia se suspende, sin borrarlo,
-- porque solo puede haber uno y este tiene que nacer en el punto descrito.
DO $$
DECLARE
    perez       UUID;
    cuenta      UUID;
    recepcion   UUID;
    paciente    UUID;
    tratamiento UUID;
    duracion    INTEGER;
    plan_nuevo  UUID;
    cita_nueva  UUID;
    fin_cita    TIMESTAMPTZ;
    prevista    RECORD;
BEGIN
    SELECT id INTO perez FROM odontologos WHERE cop = 'COP-10001';
    SELECT id INTO cuenta FROM usuarios WHERE correo = 'dr.perez@dentalcite.com';
    SELECT id INTO recepcion FROM usuarios WHERE correo = 'recepcion@dentalcite.com';
    SELECT id INTO paciente FROM fichas WHERE documento = '40987654' AND dado_de_baja_en IS NULL;
    SELECT id, duracion_minutos INTO tratamiento, duracion
    FROM tratamientos WHERE codigo = 'TRT-003' AND activo;

    IF paciente IS NULL OR tratamiento IS NULL THEN
        RAISE NOTICE 'Sin paciente o sin tratamiento de demostracion: no se siembra';
        RETURN;
    END IF;

    UPDATE planes p
    SET activo = FALSE,
        motivo_suspension = 'Reemplazado por los datos de demostración',
        actualizado_en = now()
    WHERE p.ficha_id = paciente AND p.tratamiento_id = tratamiento AND p.activo;

    INSERT INTO planes (ficha_id, tratamiento_id, odontologo_id, sesiones_previstas, creado_en)
    VALUES (paciente, tratamiento, perez, 4, TIMESTAMPTZ '2026-11-13 12:00-05')
    RETURNING id INTO plan_nuevo;

    INSERT INTO plan_sesiones (plan_id, numero)
    SELECT plan_nuevo, n FROM generate_series(1, 4) AS n;

    FOR prevista IN
        SELECT * FROM (VALUES
            (1, DATE '2026-11-13', TIME '11:00', 'ATENDIDA'),
            (2, DATE '2026-11-20', TIME '11:00', 'ATENDIDA'),
            (3, DATE '2026-11-27', TIME '11:00', 'ATENDIDA'),
            (4, DATE '2026-12-04', TIME '10:00', 'CONFIRMADA')
        ) AS v(numero, dia, hora, estado)
        ORDER BY numero
    LOOP
        cita_nueva := NULL;

        -- La hora prevista y, si en esta base esta ocupada, la primera libre del
        -- turno de mañana de Perez.
        INSERT INTO citas (codigo, ficha_id, odontologo_id, tratamiento_id, consultorio_id,
                           inicio, fin, estado, creado_por_usuario_id, creado_en, actualizado_en)
        SELECT 'CIT-' || LPAD(nextval('sq_codigo_cita')::text, 6, '0'),
               paciente, perez, tratamiento, libre.consultorio_id,
               libre.inicio, libre.fin, prevista.estado, recepcion,
               libre.inicio - INTERVAL '3 days', libre.inicio - INTERVAL '3 days'
        FROM (
            SELECT co.id AS consultorio_id, f.inicio, f.fin
            FROM (
                SELECT (prevista.dia + TIME '09:00' + m * INTERVAL '1 minute') AS local,
                       (prevista.dia + TIME '09:00' + m * INTERVAL '1 minute')
                           AT TIME ZONE 'America/Lima' AS inicio,
                       (prevista.dia + TIME '09:00' + (m + duracion) * INTERVAL '1 minute')
                           AT TIME ZONE 'America/Lima' AS fin
                FROM generate_series(0, 240 - duracion, 30) AS m
            ) f
            CROSS JOIN consultorios co
            WHERE NOT co.inoperativo
              AND NOT EXISTS (
                  SELECT 1 FROM citas c
                  WHERE c.estado <> 'CANCELADA'
                    AND (c.odontologo_id = perez OR c.consultorio_id = co.id OR c.ficha_id = paciente)
                    AND c.inicio < f.fin AND c.fin > f.inicio)
              AND NOT EXISTS (
                  SELECT 1 FROM bloqueos b
                  WHERE (b.odontologo_id = perez OR b.consultorio_id = co.id)
                    AND b.fecha_inicio < f.fin AND b.fecha_fin > f.inicio)
            ORDER BY (f.local::time = prevista.hora) DESC, f.local, co.nombre
            LIMIT 1
        ) libre
        RETURNING id, fin INTO cita_nueva, fin_cita;

        IF cita_nueva IS NULL THEN
            RAISE NOTICE 'No queda hueco el %: no se siembra esa cita', prevista.dia;
        ELSIF prevista.estado = 'ATENDIDA' THEN
            UPDATE plan_sesiones
            SET estado = 'ATENDIDA', cita_id = cita_nueva
            WHERE plan_id = plan_nuevo AND numero = prevista.numero;

            -- La transicion deja su rastro, igual que al registrar el resultado.
            INSERT INTO citas_historial (cita_id, estado_anterior, estado_nuevo, usuario_id, ocurrido_en)
            VALUES (cita_nueva, 'CONFIRMADA', 'ATENDIDA', cuenta, fin_cita + INTERVAL '10 minutes');
        END IF;
    END LOOP;
END $$;
