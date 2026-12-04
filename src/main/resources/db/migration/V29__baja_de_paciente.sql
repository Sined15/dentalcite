-- La baja de un paciente es una marca sobre su ficha y no un borrado: sus citas y
-- planes apuntan a ella con RESTRICT, y son historia clínica que hay que conservar.
--
-- Una marca sin fecha, motivo o responsable no permitiría responder quién retiró a
-- esa persona ni por qué, así que el CHECK exige los tres o ninguno.

ALTER TABLE fichas
    ADD COLUMN dado_de_baja_en TIMESTAMPTZ,
    ADD COLUMN motivo_baja VARCHAR(300),
    ADD COLUMN baja_por_usuario_id UUID REFERENCES usuarios(id) ON DELETE RESTRICT;

ALTER TABLE fichas
    ADD CONSTRAINT ck_fichas_baja_completa CHECK (
        (dado_de_baja_en IS NULL AND motivo_baja IS NULL AND baja_por_usuario_id IS NULL)
        OR (dado_de_baja_en IS NOT NULL AND motivo_baja IS NOT NULL AND baja_por_usuario_id IS NOT NULL)
    );
