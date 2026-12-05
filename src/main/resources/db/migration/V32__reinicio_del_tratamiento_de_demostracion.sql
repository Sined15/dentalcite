-- V32__reinicio_del_tratamiento_de_demostracion.sql
-- Reinicia el recorrido de demostracion del paciente Denis Cosi. La semilla
-- anterior respetaba lo hecho desde la aplicacion, de modo que sobre una base ya
-- usada quedaban dos planes y citas de pruebas anteriores mezclados con lo que se
-- queria enseñar. Aqui se borran todos los planes y citas de esa ficha -y de
-- ninguna otra- y se deja un unico plan de ortodoncia sin avance, una cita ya
-- terminada que Perez puede cerrar como atendida y la del lunes 7.
--
-- El borrado es fisico, cosa que la aplicacion nunca hace: son datos de
-- demostracion y no una historia clinica. La cuenta y la ficha se conservan.
DO $$
DECLARE
    perez       UUID;
    recepcion   UUID;
    paciente    UUID;
    tratamiento UUID;
    duracion    INTEGER;
    plan_nuevo  UUID;
    prevista    RECORD;
BEGIN
    SELECT id INTO perez FROM odontologos WHERE cop = 'COP-10001';
    SELECT id INTO recepcion FROM usuarios WHERE correo = 'recepcion@dentalcite.com';
    SELECT id, duracion_minutos INTO tratamiento, duracion
    FROM tratamientos WHERE codigo = 'TRT-003' AND activo;

    -- La misma ficha que eligio la semilla anterior.
    SELECT f.id INTO paciente
    FROM fichas f
    WHERE LOWER(TRIM(f.nombres)) LIKE 'denis%'
      AND LOWER(TRIM(f.apellidos)) LIKE 'cosi%'
      AND f.dado_de_baja_en IS NULL
      AND NOT EXISTS (SELECT 1 FROM odontologos o WHERE o.ficha_id = f.id)
    ORDER BY EXISTS (SELECT 1 FROM citas c WHERE c.ficha_id = f.id AND c.odontologo_id = perez) DESC,
             EXISTS (SELECT 1 FROM usuarios u WHERE u.ficha_id = f.id) DESC,
             f.numero_historia
    LIMIT 1;

    IF paciente IS NULL OR tratamiento IS NULL THEN
        RAISE NOTICE 'Sin paciente o sin tratamiento de demostracion: no se reinicia nada';
        RETURN;
    END IF;

    -- Los planes primero: sus sesiones se van con ellos y sueltan las citas, que
    -- mientras ocupen una sesion no se dejan borrar. La bitacora de cada cita se
    -- va con la cita.
    DELETE FROM planes WHERE ficha_id = paciente;
    DELETE FROM citas WHERE ficha_id = paciente;

    INSERT INTO planes (ficha_id, tratamiento_id, odontologo_id, sesiones_previstas)
    VALUES (paciente, tratamiento, perez, 5)
    RETURNING id INTO plan_nuevo;

    INSERT INTO plan_sesiones (plan_id, numero)
    SELECT plan_nuevo, n FROM generate_series(1, 5) AS n;

    FOR prevista IN
        SELECT * FROM (VALUES
            (DATE '2026-12-04', TIME '11:00'),
            (DATE '2026-12-07', TIME '09:30')
        ) AS v(dia, hora)
    LOOP
        -- La hora prevista y, si en esta base esta ocupada, la primera libre del
        -- turno de mañana de Perez.
        INSERT INTO citas (codigo, ficha_id, odontologo_id, tratamiento_id, consultorio_id,
                           inicio, fin, estado, creado_por_usuario_id, creado_en, actualizado_en)
        SELECT 'CIT-' || LPAD(nextval('sq_codigo_cita')::text, 6, '0'),
               paciente, perez, tratamiento, libre.consultorio_id,
               libre.inicio, libre.fin, 'CONFIRMADA', recepcion,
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
                    AND (c.odontologo_id = perez OR c.consultorio_id = co.id)
                    AND c.inicio < f.fin AND c.fin > f.inicio)
              AND NOT EXISTS (
                  SELECT 1 FROM bloqueos b
                  WHERE (b.odontologo_id = perez OR b.consultorio_id = co.id)
                    AND b.fecha_inicio < f.fin AND b.fecha_fin > f.inicio)
            ORDER BY (f.local::time = prevista.hora) DESC, f.local, co.nombre
            LIMIT 1
        ) libre;

        IF NOT FOUND THEN
            RAISE NOTICE 'No queda hueco el %: no se siembra esa cita', prevista.dia;
        END IF;
    END LOOP;
END $$;
