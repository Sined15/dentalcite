-- V34__reinicio_de_los_tratamientos_por_cerrar.sql
-- Vuelve a dejar listos los dos tratamientos que se enseñan, para que Perez
-- cierre sus citas y el avance aparezca en el seguimiento:
--
--   * Denis Cosi: plan de ortodoncia de cinco sesiones sin avance, la cita del
--     viernes 4 por cerrar y la del lunes 7.
--   * Rosa Delgado: plan de ortodoncia de cuatro sesiones con tres ya atendidas y
--     la cita del viernes 4 por cerrar.
--
-- Las semillas anteriores ya corrieron y lo hecho desde la aplicacion las ha
-- dejado a medias, asi que se borra antes de sembrar. De Denis se van todos sus
-- planes y citas; de Rosa solo los de ortodoncia (sus planes de ese tratamiento y
-- las citas de ese tratamiento con Perez). El borrado es fisico, cosa que la
-- aplicacion nunca hace: son datos de demostracion y no una historia clinica.
DO $$
DECLARE
    perez       UUID;
    cuenta      UUID;
    recepcion   UUID;
    denis       UUID;
    rosa        UUID;
    tratamiento UUID;
    duracion    INTEGER;
    plan_denis  UUID;
    plan_rosa   UUID;
    plan_actual UUID;
    cita_nueva  UUID;
    fin_cita    TIMESTAMPTZ;
    prevista    RECORD;
BEGIN
    SELECT id INTO perez FROM odontologos WHERE cop = 'COP-10001';
    SELECT id INTO cuenta FROM usuarios WHERE correo = 'dr.perez@dentalcite.com';
    SELECT id INTO recepcion FROM usuarios WHERE correo = 'recepcion@dentalcite.com';
    SELECT id, duracion_minutos INTO tratamiento, duracion
    FROM tratamientos WHERE codigo = 'TRT-003' AND activo;

    IF perez IS NULL OR tratamiento IS NULL THEN
        RAISE NOTICE 'Sin odontologo o sin tratamiento de demostracion: no se reinicia nada';
        RETURN;
    END IF;

    -- La misma ficha que eligieron las semillas anteriores.
    SELECT f.id INTO denis
    FROM fichas f
    WHERE LOWER(TRIM(f.nombres)) LIKE 'denis%'
      AND LOWER(TRIM(f.apellidos)) LIKE 'cosi%'
      AND f.dado_de_baja_en IS NULL
      AND NOT EXISTS (SELECT 1 FROM odontologos o WHERE o.ficha_id = f.id)
    ORDER BY EXISTS (SELECT 1 FROM citas c WHERE c.ficha_id = f.id AND c.odontologo_id = perez) DESC,
             EXISTS (SELECT 1 FROM usuarios u WHERE u.ficha_id = f.id) DESC,
             f.numero_historia
    LIMIT 1;

    SELECT id INTO rosa FROM fichas WHERE documento = '40987654' AND dado_de_baja_en IS NULL;

    -- Los planes primero: sus sesiones se van con ellos y sueltan las citas, que
    -- mientras ocupen una sesion no se dejan borrar. Se borra todo lo de los dos
    -- antes de sembrar nada, para que las horas previstas queden libres.
    DELETE FROM planes WHERE ficha_id = denis;
    DELETE FROM citas WHERE ficha_id = denis;
    DELETE FROM planes WHERE ficha_id = rosa AND tratamiento_id = tratamiento;
    DELETE FROM citas
    WHERE ficha_id = rosa AND tratamiento_id = tratamiento AND odontologo_id = perez;

    IF denis IS NOT NULL THEN
        INSERT INTO planes (ficha_id, tratamiento_id, odontologo_id, sesiones_previstas)
        VALUES (denis, tratamiento, perez, 5)
        RETURNING id INTO plan_denis;

        INSERT INTO plan_sesiones (plan_id, numero)
        SELECT plan_denis, n FROM generate_series(1, 5) AS n;
    END IF;

    IF rosa IS NOT NULL THEN
        INSERT INTO planes (ficha_id, tratamiento_id, odontologo_id, sesiones_previstas, creado_en)
        VALUES (rosa, tratamiento, perez, 4, TIMESTAMPTZ '2026-11-13 12:00-05')
        RETURNING id INTO plan_rosa;

        INSERT INTO plan_sesiones (plan_id, numero)
        SELECT plan_rosa, n FROM generate_series(1, 4) AS n;
    END IF;

    -- «sesion» es la que ocupa una cita ya atendida; las que quedan por cerrar o
    -- por venir no ocupan ninguna todavia.
    FOR prevista IN
        SELECT * FROM (VALUES
            ('ROSA',  1,    DATE '2026-11-13', TIME '11:00', 'ATENDIDA'),
            ('ROSA',  2,    DATE '2026-11-20', TIME '11:00', 'ATENDIDA'),
            ('ROSA',  3,    DATE '2026-11-27', TIME '11:00', 'ATENDIDA'),
            ('ROSA',  NULL, DATE '2026-12-04', TIME '10:00', 'CONFIRMADA'),
            ('DENIS', NULL, DATE '2026-12-04', TIME '11:00', 'CONFIRMADA'),
            ('DENIS', NULL, DATE '2026-12-07', TIME '09:30', 'CONFIRMADA')
        ) AS v(quien, sesion, dia, hora, estado)
    LOOP
        plan_actual := CASE prevista.quien WHEN 'ROSA' THEN plan_rosa ELSE plan_denis END;
        CONTINUE WHEN plan_actual IS NULL;
        cita_nueva := NULL;

        -- La hora prevista y, si en esta base esta ocupada, la primera libre del
        -- turno de mañana de Perez.
        INSERT INTO citas (codigo, ficha_id, odontologo_id, tratamiento_id, consultorio_id,
                           inicio, fin, estado, creado_por_usuario_id, creado_en, actualizado_en)
        SELECT 'CIT-' || LPAD(nextval('sq_codigo_cita')::text, 6, '0'),
               p.ficha_id, perez, tratamiento, libre.consultorio_id,
               libre.inicio, libre.fin, prevista.estado, recepcion,
               libre.inicio - INTERVAL '3 days', libre.inicio - INTERVAL '3 days'
        FROM planes p
        CROSS JOIN LATERAL (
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
                    AND (c.odontologo_id = perez OR c.consultorio_id = co.id OR c.ficha_id = p.ficha_id)
                    AND c.inicio < f.fin AND c.fin > f.inicio)
              AND NOT EXISTS (
                  SELECT 1 FROM bloqueos b
                  WHERE (b.odontologo_id = perez OR b.consultorio_id = co.id)
                    AND b.fecha_inicio < f.fin AND b.fecha_fin > f.inicio)
            ORDER BY (f.local::time = prevista.hora) DESC, f.local, co.nombre
            LIMIT 1
        ) libre
        WHERE p.id = plan_actual
        RETURNING id, fin INTO cita_nueva, fin_cita;

        IF cita_nueva IS NULL THEN
            RAISE NOTICE 'No queda hueco el %: no se siembra esa cita', prevista.dia;
        ELSIF prevista.estado = 'ATENDIDA' THEN
            UPDATE plan_sesiones
            SET estado = 'ATENDIDA', cita_id = cita_nueva
            WHERE plan_id = plan_actual AND numero = prevista.sesion;

            -- La transicion deja su rastro, igual que al registrar el resultado.
            INSERT INTO citas_historial (cita_id, estado_anterior, estado_nuevo, usuario_id, ocurrido_en)
            VALUES (cita_nueva, 'CONFIRMADA', 'ATENDIDA', cuenta, fin_cita + INTERVAL '10 minutes');
        END IF;
    END LOOP;

    -- Las sesiones ya atendidas de Rosa quedan cerradas por Perez, que es quien
    -- firma el plan: proximo control a la semana y cuidados del catalogo.
    UPDATE plan_sesiones s
    SET estado = 'CERRADA',
        proximo_control = (c.inicio AT TIME ZONE 'America/Lima')::date + 7,
        observacion = CASE s.numero
            WHEN 1 THEN 'Los primeros días puede sentir presión en los dientes; es esperable.'
            WHEN 2 THEN 'Cepillarse después de cada comida, con cuidado alrededor de los brackets.'
            ELSE 'Evitar alimentos duros o pegajosos que puedan despegar los brackets.'
        END
    FROM citas c
    WHERE s.plan_id = plan_rosa AND c.id = s.cita_id;

    INSERT INTO plan_sesion_recomendaciones (sesion_id, recomendacion_id)
    SELECT s.id, r.id
    FROM (VALUES
        (1, 'Mantener dieta blanda y evitar alimentos irritantes o muy calientes.'),
        (1, 'Tomar los analgésicos recetados en caso de dolor persistente.'),
        (2, 'Uso estricto de seda dental y cepillado suave en la zona tratada.'),
        (3, 'Uso estricto de seda dental y cepillado suave en la zona tratada.'),
        (3, 'Mantener dieta blanda y evitar alimentos irritantes o muy calientes.')
    ) AS v(numero, descripcion)
    JOIN plan_sesiones s ON s.plan_id = plan_rosa AND s.numero = v.numero AND s.estado = 'CERRADA'
    JOIN recomendaciones r ON r.descripcion = v.descripcion;
END $$;
