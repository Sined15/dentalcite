-- V28__agenda_de_demostracion_al_dia.sql
-- La agenda de V24 se calcula sobre CURRENT_DATE, pero una migración corre una
-- sola vez: en una base que lleva semanas viva, toda esa agenda ha ido cayendo al
-- pasado. Las citas «por venir» ya vencieron, «Mi agenda» no enseña nada futuro y
-- «Por cerrar» se llena de lo que debía ser la próxima semana. Esta migración las
-- vuelve a colocar alrededor de hoy con el mismo reparto de V24.
--
-- En una base recién creada V24 acaba de correr con la misma fecha, así que aquí
-- los desplazamientos salen a cero y las citas no cambian de día.
--
-- Se actualiza en vez de borrar y resembrar porque la base de trabajo guarda lo
-- que se ha construido a mano para demostrar, y eso no se toca:
--
--   * **Solo se mueven las citas de la semilla.** Se reconocen por su huella: V24
--     les puso `creado_en` exactamente diez días antes de `inicio`, cosa que una
--     reserva real no produce, y además coinciden paciente, tratamiento,
--     consultorio, autor y hora.
--   * **Solo las que siguen en el estado sembrado.** Si alguien cerró o canceló
--     una a mano, esa historia es suya.
--   * **Ninguna que ocupe una sesión de un plan.** La sesión cuenta lo que pasó en
--     esa fecha, y su próximo control se fijó a partir de ella.
--
-- Una CONFIRMADA puede encontrarse su nuevo sitio ocupado por una reserva hecha a
-- mano. Las exclusiones de V13 la rechazarían y, sin capturarlo, la aplicación no
-- arrancaría por culpa de unos datos de demostración, así que esa cita se queda
-- donde estaba. Se recorre de la fecha más lejana a la más cercana para que cada
-- cita desaloje su hueco antes de que llegue la siguiente: en una base poco
-- envejecida, el destino de una es el lugar que aún ocupa otra.
--
-- Envejecerá igual que V24. Los feriados no se tocan: V1 y V27 ya cubren el
-- horizonte de reserva.
DO $$
DECLARE
    fila RECORD;
    desplazamiento INTERVAL;
BEGIN
    FOR fila IN
        WITH habiles_pasados AS (
            SELECT d::date AS fecha, row_number() OVER (ORDER BY d DESC) AS n
            FROM generate_series(CURRENT_DATE - 30, CURRENT_DATE - 1, INTERVAL '1 day') AS d
            WHERE EXTRACT(ISODOW FROM d) <= 5
              AND NOT EXISTS (SELECT 1 FROM feriados f WHERE f.fecha = d::date)
        ),
        habiles_futuros AS (
            SELECT d::date AS fecha, row_number() OVER (ORDER BY d) AS n
            FROM generate_series(CURRENT_DATE + 1, CURRENT_DATE + 30, INTERVAL '1 day') AS d
            WHERE EXTRACT(ISODOW FROM d) <= 5
              AND NOT EXISTS (SELECT 1 FROM feriados f WHERE f.fecha = d::date)
        ),
        agenda AS (
            -- El mismo reparto que V24, fila por fila.
            SELECT * FROM (VALUES
                ('pasado', 5, TIME '09:00', '45110001', 'TRT-001', 'Consultorio 1', 'ATENDIDA',   'recepcion@dentalcite.com'),
                ('pasado', 5, TIME '10:00', '45110003', 'TRT-002', 'Consultorio 1', 'ATENDIDA',   'recepcion@dentalcite.com'),
                ('pasado', 3, TIME '09:30', '45110002', 'TRT-003', 'Consultorio 2', 'NO_ASISTIO', 'recepcion@dentalcite.com'),
                ('pasado', 2, TIME '09:00', '40987654', 'TRT-002', 'Consultorio 1', 'ATENDIDA',   'paciente@demo.com'),
                ('pasado', 1, TIME '09:00', '45110005', 'TRT-001', 'Consultorio 1', 'CONFIRMADA', 'recepcion@dentalcite.com'),
                ('futuro', 1, TIME '09:00', '45110001', 'TRT-003', 'Consultorio 1', 'CONFIRMADA', 'recepcion@dentalcite.com'),
                ('futuro', 1, TIME '10:00', '45110003', 'TRT-001', 'Consultorio 1', 'CONFIRMADA', 'recepcion@dentalcite.com'),
                ('futuro', 2, TIME '09:00', '45110006', 'TRT-002', 'Consultorio 1', 'CONFIRMADA', 'recepcion@dentalcite.com'),
                ('futuro', 3, TIME '09:30', '40987654', 'TRT-003', 'Consultorio 2', 'CONFIRMADA', 'paciente@demo.com'),
                ('futuro', 4, TIME '11:00', '45110004', 'TRT-001', 'Consultorio 1', 'CANCELADA',  'recepcion@dentalcite.com')
            ) AS v(cuando, n, hora, documento, tratamiento, consultorio, estado, autor)
        )
        SELECT c.id,
               c.codigo,
               (COALESCE(hp.fecha, hf.fecha) + a.hora) AT TIME ZONE 'America/Lima' AS inicio_nuevo,
               c.inicio
        FROM agenda a
        JOIN fichas f        ON f.documento = a.documento
        JOIN odontologos o   ON o.cop = 'COP-10001'
        JOIN tratamientos t  ON t.codigo = a.tratamiento
        JOIN consultorios co ON co.nombre = a.consultorio
        JOIN usuarios u      ON u.correo = a.autor
        JOIN citas c         ON c.ficha_id = f.id
                            AND c.odontologo_id = o.id
                            AND c.tratamiento_id = t.id
                            AND c.consultorio_id = co.id
                            AND c.creado_por_usuario_id = u.id
                            AND c.estado = a.estado
                            AND (c.inicio AT TIME ZONE 'America/Lima')::time = a.hora
                            AND c.creado_en = c.inicio - INTERVAL '10 days'
        LEFT JOIN habiles_pasados hp ON a.cuando = 'pasado' AND hp.n = a.n
        LEFT JOIN habiles_futuros hf ON a.cuando = 'futuro' AND hf.n = a.n
        WHERE COALESCE(hp.fecha, hf.fecha) IS NOT NULL
          AND NOT EXISTS (SELECT 1 FROM plan_sesiones s WHERE s.cita_id = c.id)
        ORDER BY inicio_nuevo DESC
    LOOP
        desplazamiento := fila.inicio_nuevo - fila.inicio;

        BEGIN
            -- `creado_en` viaja con la cita: la reserva sigue siendo anterior a
            -- ella, y la huella se conserva por si hay que volver a moverla.
            UPDATE citas
            SET inicio = inicio + desplazamiento,
                fin = fin + desplazamiento,
                creado_en = creado_en + desplazamiento,
                actualizado_en = actualizado_en + desplazamiento
            WHERE id = fila.id;

            -- La bitácora acompaña a su cita. El tope corrige también lo que V24
            -- dejó en la cancelada: dos días antes de una cita próxima puede caer
            -- en el futuro, y una transición no puede fecharse en lo que aún no ha
            -- pasado.
            UPDATE citas_historial
            SET ocurrido_en = LEAST(ocurrido_en + desplazamiento, now())
            WHERE cita_id = fila.id;
        EXCEPTION WHEN exclusion_violation THEN
            RAISE NOTICE 'La cita % se queda donde estaba: su nuevo sitio está ocupado', fila.codigo;
        END;
    END LOOP;
END $$;
