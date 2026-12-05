-- V31__tratamiento_en_curso_de_demostracion.sql
-- Deja listo para demostrar el recorrido completo de un tratamiento con el
-- paciente Denis Cosi y el odontologo Perez: un plan activo, una cita ya
-- terminada que el odontologo puede cerrar como atendida -y que al cerrarla
-- ocupa la primera sesion pendiente- y la siguiente, el lunes 7 de diciembre.
--
-- Al contrario que la agenda de las semillas anteriores, las dos fechas son
-- fijas: es una demostracion con dia señalado y no una agenda que deba rodear al
-- dia en que se migra.
--
-- La ficha se reconoce por nombre y apellido, porque en una base viva la persona
-- puede haberse registrado ya por el portal con su propio documento. Solo si no
-- existe se crea, sin cuenta, como un alta en el mostrador. Lo mismo con el
-- plan: si ya tiene uno activo se respeta y las citas son de ese tratamiento.
DO $$
DECLARE
    perez       UUID;
    recepcion   UUID;
    paciente    UUID;
    de_baja     BOOLEAN;
    tratamiento UUID;
    duracion    INTEGER;
    plan_nuevo  UUID;
    dia         DATE;
BEGIN
    SELECT id INTO perez FROM odontologos WHERE cop = 'COP-10001';
    SELECT id INTO recepcion FROM usuarios WHERE correo = 'recepcion@dentalcite.com';

    -- Si hubiera mas de una ficha con ese nombre, manda la que ya tiene citas con
    -- Perez y, despues, la que tiene cuenta.
    SELECT f.id, f.dado_de_baja_en IS NOT NULL INTO paciente, de_baja
    FROM fichas f
    WHERE LOWER(TRIM(f.nombres)) LIKE 'denis%'
      AND LOWER(TRIM(f.apellidos)) LIKE 'cosi%'
      AND NOT EXISTS (SELECT 1 FROM odontologos o WHERE o.ficha_id = f.id)
    ORDER BY EXISTS (SELECT 1 FROM citas c WHERE c.ficha_id = f.id AND c.odontologo_id = perez) DESC,
             EXISTS (SELECT 1 FROM usuarios u WHERE u.ficha_id = f.id) DESC,
             f.numero_historia
    LIMIT 1;

    IF paciente IS NULL THEN
        INSERT INTO fichas (documento, telefono, nombres, apellidos, numero_historia)
        VALUES ('45110007', '987100007', 'Denis', 'Cosi',
                'HC-' || LPAD(nextval('sq_historia_clinica')::text, 5, '0'))
        ON CONFLICT DO NOTHING
        RETURNING id INTO paciente;

        IF paciente IS NULL THEN
            RAISE NOTICE 'El documento de demostracion ya esta ocupado: no se siembra el tratamiento';
            RETURN;
        END IF;

        INSERT INTO consentimientos (ficha_id, version_texto) VALUES (paciente, '1.0');
    ELSIF de_baja THEN
        RAISE NOTICE 'El paciente esta dado de baja: no se siembra el tratamiento';
        RETURN;
    END IF;

    -- El tratamiento: el del plan activo; si no hay, el de su ultima cita con
    -- Perez; si tampoco, el control de ortodoncia. Siempre uno que Perez ejerza.
    SELECT t.id, t.duracion_minutos INTO tratamiento, duracion
    FROM tratamientos t
    JOIN odontologo_especialidad oe ON oe.especialidad_id = t.especialidad_id AND oe.odontologo_id = perez
    LEFT JOIN planes p ON p.tratamiento_id = t.id AND p.ficha_id = paciente AND p.activo
    LEFT JOIN LATERAL (
        SELECT MAX(c.inicio) AS ultima
        FROM citas c
        WHERE c.ficha_id = paciente AND c.odontologo_id = perez
          AND c.tratamiento_id = t.id AND c.estado <> 'CANCELADA'
    ) h ON TRUE
    WHERE t.activo
    ORDER BY (p.id IS NOT NULL) DESC,
             (p.odontologo_id = perez) DESC NULLS LAST,
             h.ultima DESC NULLS LAST,
             (t.codigo = 'TRT-003') DESC,
             t.codigo
    LIMIT 1;

    IF tratamiento IS NULL THEN
        RAISE NOTICE 'El odontologo no ejerce ningun tratamiento activo: no se siembra';
        RETURN;
    END IF;

    IF NOT EXISTS (SELECT 1 FROM planes p
                   WHERE p.ficha_id = paciente AND p.tratamiento_id = tratamiento AND p.activo) THEN
        INSERT INTO planes (ficha_id, tratamiento_id, odontologo_id, sesiones_previstas)
        VALUES (paciente, tratamiento, perez, 4)
        RETURNING id INTO plan_nuevo;

        INSERT INTO plan_sesiones (plan_id, numero)
        SELECT plan_nuevo, n FROM generate_series(1, 4) AS n;

        -- Igual que al crear un plan desde la aplicacion: lo ya atendido en los
        -- ultimos 90 dias ocupa sesiones, dejando siempre una pendiente.
        UPDATE plan_sesiones s
        SET estado = 'ATENDIDA', cita_id = a.id
        FROM (
            SELECT c.id, row_number() OVER (ORDER BY c.inicio) AS n
            FROM citas c
            WHERE c.ficha_id = paciente AND c.tratamiento_id = tratamiento
              AND c.estado = 'ATENDIDA'
              AND c.inicio >= now() - INTERVAL '90 days' AND c.inicio < now()
              AND NOT EXISTS (SELECT 1 FROM plan_sesiones ps WHERE ps.cita_id = c.id)
        ) a
        WHERE s.plan_id = plan_nuevo AND s.numero = a.n AND a.n < 4;
    END IF;

    -- El viernes 4 es la cita por cerrar y el lunes 7 la que viene.
    FOREACH dia IN ARRAY ARRAY[DATE '2026-12-04', DATE '2026-12-07'] LOOP
        CONTINUE WHEN EXISTS (
            SELECT 1 FROM citas c
            WHERE c.ficha_id = paciente AND c.odontologo_id = perez
              AND c.tratamiento_id = tratamiento AND c.estado <> 'CANCELADA'
              AND (c.inicio AT TIME ZONE 'America/Lima')::date = dia);

        -- La primera hora libre dentro del turno de mañana de Perez, empezando
        -- por las 11:00. Se descarta lo que choque con otra cita suya, del
        -- paciente o del consultorio, y lo que caiga en un bloqueo: en una base
        -- viva puede haber reservas hechas a mano en esos dias.
        INSERT INTO citas (codigo, ficha_id, odontologo_id, tratamiento_id, consultorio_id,
                           inicio, fin, estado, creado_por_usuario_id, creado_en, actualizado_en)
        SELECT 'CIT-' || LPAD(nextval('sq_codigo_cita')::text, 6, '0'),
               paciente, perez, tratamiento, libre.consultorio_id,
               libre.inicio, libre.fin, 'CONFIRMADA', recepcion,
               libre.inicio - INTERVAL '3 days', libre.inicio - INTERVAL '3 days'
        FROM (
            SELECT co.id AS consultorio_id, f.inicio, f.fin
            FROM (
                SELECT (dia + TIME '09:00' + m * INTERVAL '1 minute') AS local,
                       (dia + TIME '09:00' + m * INTERVAL '1 minute') AT TIME ZONE 'America/Lima' AS inicio,
                       (dia + TIME '09:00' + (m + duracion) * INTERVAL '1 minute')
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
            ORDER BY (f.local::time >= TIME '11:00') DESC, f.local, co.nombre
            LIMIT 1
        ) libre;

        IF NOT FOUND THEN
            RAISE NOTICE 'No queda hueco el %: no se siembra esa cita', dia;
        END IF;
    END LOOP;
END $$;
