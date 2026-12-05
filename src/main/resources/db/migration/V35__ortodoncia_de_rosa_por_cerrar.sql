-- V35__ortodoncia_de_rosa_por_cerrar.sql
-- Vuelve a dejar el tratamiento de ortodoncia de Rosa Delgado a una cita de
-- completarse para que Perez lo cierre: tres sesiones atendidas y cerradas con
-- sus recomendaciones, y la cuarta cita ya terminada y por cerrar.
--
-- Solo se borra la ortodoncia: sus planes de ese tratamiento y las citas de ese
-- tratamiento con Perez. El borrado es fisico, cosa que la aplicacion nunca hace:
-- son datos de demostracion y no una historia clinica.
--
-- Las fechas se calculan al migrar: la cita por cerrar cae en el ultimo dia habil
-- anterior, y asi se puede cerrar el mismo dia del despliegue; las atendidas, una,
-- dos y tres semanas antes.
DO $$
DECLARE
    perez       UUID;
    cuenta      UUID;
    recepcion   UUID;
    rosa        UUID;
    tratamiento UUID;
    duracion    INTEGER;
    plan_nuevo  UUID;
    cita_nueva  UUID;
    fin_cita    TIMESTAMPTZ;
    ultimo      DATE;
    dia         DATE;
    estado_cita TEXT;
BEGIN
    SELECT id INTO perez FROM odontologos WHERE cop = 'COP-10001';
    SELECT id INTO cuenta FROM usuarios WHERE correo = 'dr.perez@dentalcite.com';
    SELECT id INTO recepcion FROM usuarios WHERE correo = 'recepcion@dentalcite.com';
    SELECT id INTO rosa FROM fichas WHERE documento = '40987654' AND dado_de_baja_en IS NULL;
    SELECT id, duracion_minutos INTO tratamiento, duracion
    FROM tratamientos WHERE codigo = 'TRT-003' AND activo;

    IF perez IS NULL OR rosa IS NULL OR tratamiento IS NULL THEN
        RAISE NOTICE 'Sin odontologo, paciente o tratamiento de demostracion: no se reinicia nada';
        RETURN;
    END IF;

    -- Los planes primero: sus sesiones se van con ellos y sueltan las citas.
    DELETE FROM planes WHERE ficha_id = rosa AND tratamiento_id = tratamiento;
    DELETE FROM citas
    WHERE ficha_id = rosa AND tratamiento_id = tratamiento AND odontologo_id = perez;

    ultimo := (now() AT TIME ZONE 'America/Lima')::date - 1;
    WHILE EXTRACT(ISODOW FROM ultimo) > 5
          OR EXISTS (SELECT 1 FROM feriados WHERE fecha = ultimo) LOOP
        ultimo := ultimo - 1;
    END LOOP;

    INSERT INTO planes (ficha_id, tratamiento_id, odontologo_id, sesiones_previstas, creado_en)
    VALUES (rosa, tratamiento, perez, 4, ((ultimo - 21) + TIME '12:00') AT TIME ZONE 'America/Lima')
    RETURNING id INTO plan_nuevo;

    INSERT INTO plan_sesiones (plan_id, numero)
    SELECT plan_nuevo, n FROM generate_series(1, 4) AS n;

    FOR numero_sesion IN 1..4 LOOP
        dia := ultimo - 7 * (4 - numero_sesion);
        WHILE EXTRACT(ISODOW FROM dia) > 5
              OR EXISTS (SELECT 1 FROM feriados WHERE fecha = dia) LOOP
            dia := dia - 1;
        END LOOP;
        estado_cita := CASE WHEN numero_sesion = 4 THEN 'CONFIRMADA' ELSE 'ATENDIDA' END;
        cita_nueva := NULL;

        -- Las 10:00 y, si estan ocupadas, la primera libre del turno de mañana.
        INSERT INTO citas (codigo, ficha_id, odontologo_id, tratamiento_id, consultorio_id,
                           inicio, fin, estado, creado_por_usuario_id, creado_en, actualizado_en)
        SELECT 'CIT-' || LPAD(nextval('sq_codigo_cita')::text, 6, '0'),
               rosa, perez, tratamiento, libre.consultorio_id,
               libre.inicio, libre.fin, estado_cita, recepcion,
               libre.inicio - INTERVAL '3 days', libre.inicio - INTERVAL '3 days'
        FROM (
            SELECT co.id AS consultorio_id, f.inicio, f.fin
            FROM (
                SELECT (dia + TIME '09:00' + m * INTERVAL '1 minute') AS local,
                       (dia + TIME '09:00' + m * INTERVAL '1 minute')
                           AT TIME ZONE 'America/Lima' AS inicio,
                       (dia + TIME '09:00' + (m + duracion) * INTERVAL '1 minute')
                           AT TIME ZONE 'America/Lima' AS fin
                FROM generate_series(0, 240 - duracion, 30) AS m
            ) f
            CROSS JOIN consultorios co
            WHERE NOT co.inoperativo
              AND NOT EXISTS (
                  SELECT 1 FROM citas c
                  WHERE c.estado <> 'CANCELADA'
                    AND (c.odontologo_id = perez OR c.consultorio_id = co.id OR c.ficha_id = rosa)
                    AND c.inicio < f.fin AND c.fin > f.inicio)
              AND NOT EXISTS (
                  SELECT 1 FROM bloqueos b
                  WHERE (b.odontologo_id = perez OR b.consultorio_id = co.id)
                    AND b.fecha_inicio < f.fin AND b.fecha_fin > f.inicio)
            ORDER BY (f.local::time = TIME '10:00') DESC, f.local, co.nombre
            LIMIT 1
        ) libre
        RETURNING id, fin INTO cita_nueva, fin_cita;

        IF cita_nueva IS NULL THEN
            RAISE NOTICE 'No queda hueco el %: no se siembra esa cita', dia;
        ELSIF estado_cita = 'ATENDIDA' THEN
            UPDATE plan_sesiones
            SET estado = 'CERRADA',
                cita_id = cita_nueva,
                proximo_control = dia + 7,
                observacion = CASE numero_sesion
                    WHEN 1 THEN 'Los primeros días puede sentir presión en los dientes; es esperable.'
                    WHEN 2 THEN 'Cepillarse después de cada comida, con cuidado alrededor de los brackets.'
                    ELSE 'Evitar alimentos duros o pegajosos que puedan despegar los brackets.'
                END
            WHERE plan_id = plan_nuevo AND numero = numero_sesion;

            -- La transicion deja su rastro, igual que al registrar el resultado.
            INSERT INTO citas_historial (cita_id, estado_anterior, estado_nuevo, usuario_id, ocurrido_en)
            VALUES (cita_nueva, 'CONFIRMADA', 'ATENDIDA', cuenta, fin_cita + INTERVAL '10 minutes');
        END IF;
    END LOOP;

    INSERT INTO plan_sesion_recomendaciones (sesion_id, recomendacion_id)
    SELECT s.id, r.id
    FROM (VALUES
        (1, 'Mantener dieta blanda y evitar alimentos irritantes o muy calientes.'),
        (1, 'Tomar los analgésicos recetados en caso de dolor persistente.'),
        (2, 'Uso estricto de seda dental y cepillado suave en la zona tratada.'),
        (3, 'Uso estricto de seda dental y cepillado suave en la zona tratada.'),
        (3, 'Mantener dieta blanda y evitar alimentos irritantes o muy calientes.')
    ) AS v(numero, descripcion)
    JOIN plan_sesiones s ON s.plan_id = plan_nuevo AND s.numero = v.numero AND s.estado = 'CERRADA'
    JOIN recomendaciones r ON r.descripcion = v.descripcion;
END $$;
