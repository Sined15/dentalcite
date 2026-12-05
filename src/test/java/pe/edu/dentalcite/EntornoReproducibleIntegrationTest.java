package pe.edu.dentalcite;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.MigrationState;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.core.io.ClassPathResource;
import org.springframework.http.MediaType;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.context.WebApplicationContext;
import pe.edu.dentalcite.bloqueo.domain.Bloqueo;
import pe.edu.dentalcite.bloqueo.repository.BloqueoRepository;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.ZoneOffset;
import java.util.Arrays;
import java.util.List;
import java.util.TimeZone;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * Entorno reproducible.
 *
 * <p>Cubre los criterios que sí son verificables desde el backend: los datos de
 * demostración, la idempotencia de Flyway y el almacenamiento en UTC. El criterio
 * de «una sola orden de composición» se verifica levantando el compose, no desde
 * aquí.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class EntornoReproducibleIntegrationTest {

    private static final ZoneId LIMA = ZoneId.of("America/Lima");

    /** Las ocho especialidades del caso simulado del informe (§3.5 Supuestos). */
    private static final List<String> ESPECIALIDADES_DEL_CASO = List.of(
            "Odontología General", "Ortodoncia", "Endodoncia", "Periodoncia",
            "Odontopediatría", "Cirugía Bucal y Maxilofacial", "Rehabilitación Oral",
            "Odontología Estética");

    /** Los siete odontólogos: COP-10001 en V8, COP-10002 en V15, el resto en V20. */
    private static final List<String> COPS_DEL_CASO = List.of(
            "COP-10001", "COP-10002", "COP-10003", "COP-10004", "COP-10005",
            "COP-10006", "COP-10007");

    /**
     * Los pacientes de demostración de `V22`, por documento. Antes había ocho
     * fichas y siete eran de odontólogos —cada uno necesita una para vincular su
     * cuenta con su registro—, así que el padrón no servía para demostrar la
     * búsqueda, la reserva desde recepción ni la ficha clínica sin dar altas a
     * mano, que es lo que la semilla existe para evitar.
     */
    private static final List<String> PACIENTES_DEL_CASO = List.of(
            "45110001", "45110002", "45110003", "45110004", "45110005", "45110006");

    private MockMvc mockMvc;

    @Autowired
    private WebApplicationContext context;

    @Autowired
    private JdbcTemplate jdbcTemplate;

    @Autowired
    private Flyway flyway;

    @Autowired
    private BloqueoRepository bloqueoRepository;

    @Autowired
    private pe.edu.dentalcite.consultorio.repository.ConsultorioRepository consultorioRepository;

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders
                .webAppContextSetup(context)
                .apply(springSecurity())
                .build();
    }

    private int contar(String tabla) {
        Integer n = jdbcTemplate.queryForObject("SELECT COUNT(*) FROM " + tabla, Integer.class);
        return n == null ? 0 : n;
    }

    // ---------------------------------------------------------------- datos semilla

    @Test
    void alArrancar_existenLosDatosSemillaDelCatalogoYLaAgenda() {
        // «existirán las especialidades, los consultorios, los feriados [y] el
        // catálogo de recomendaciones». Los consultorios del caso se cuentan por
        // nombre: la base del contenedor la comparten todas las pruebas de
        // integración y varias crean los suyos, así que un `COUNT(*)` a secas
        // pasaría en verde con la semilla incompleta. Las ocho especialidades y
        // los siete odontólogos se comprueban abajo, uno a uno y por eso mismo.
        Integer consultorios = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM consultorios WHERE nombre LIKE 'Consultorio %'", Integer.class);
        assertTrue(consultorios != null && consultorios >= 5,
                "el caso simulado tiene cinco consultorios");
        assertTrue(contar("feriados") >= 1, "faltan feriados sembrados");
        assertTrue(contar("recomendaciones") >= 1, "falta el catálogo cerrado de recomendaciones");
        // V15 añade lo que faltaba para que la agenda exista de arranque: sin
        // tratamientos el motor de disponibilidad no puede ni invocarse, y sin
        // horario declarado no propone ninguna franja. Demostrarlo
        // exigía entonces darlos de alta a mano.
        assertTrue(contar("tratamientos") >= 1, "faltan tratamientos sembrados");
        assertTrue(contar("horarios_atencion") >= 1, "ningún odontólogo tiene horario declarado");
    }

    /**
     * El caso simulado del informe: ocho especialidades, cinco consultorios y
     * siete odontólogos (§3.5 Supuestos). Contarlos no bastaría, y no solo porque
     * otras pruebas dejen filas en la base compartida: un odontólogo sin horario
     * declarado no existe para el motor de disponibilidad, y una especialidad que
     * nadie ejerce no puede proponer ninguna franja. Sembrarlos así sería no
     * sembrarlos, y se pide que la demostración arranque sin ningún alta
     * manual.
     */
    @Test
    void alArrancar_laSemillaReproduceElCasoSimuladoDelInforme() {
        for (String especialidad : ESPECIALIDADES_DEL_CASO) {
            Integer sembrada = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM especialidades WHERE nombre = ? AND activo",
                    Integer.class, especialidad);
            assertEquals(1, sembrada == null ? -1 : sembrada,
                    "falta la especialidad del caso simulado: " + especialidad);

            Integer quienLaEjerce = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM odontologo_especialidad oe
                    JOIN odontologos o ON o.id = oe.odontologo_id AND o.activo
                    JOIN especialidades e ON e.id = oe.especialidad_id
                    WHERE e.nombre = ?
                    """, Integer.class, especialidad);
            assertTrue(quienLaEjerce != null && quienLaEjerce >= 1,
                    "ningún odontólogo ejerce " + especialidad + ": no puede proponer franjas");
        }

        for (String cop : COPS_DEL_CASO) {
            Integer conHorario = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*) FROM horarios_atencion h
                    JOIN odontologos o ON o.id = h.odontologo_id AND o.activo
                    WHERE o.cop = ?
                    """, Integer.class, cop);
            assertTrue(conHorario != null && conHorario >= 1,
                    "el odontólogo " + cop + " no está sembrado o no tiene horario declarado");
        }
    }

    @Test
    void alArrancar_existeUnaCuentaPorCadaUnoDeLosCuatroRoles() {
        for (String rol : Arrays.asList("ADMINISTRADOR", "RECEPCIONISTA", "ODONTOLOGO", "PACIENTE")) {
            Integer n = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM usuarios WHERE rol = ? AND activo", Integer.class, rol);
            assertTrue(n != null && n >= 1, "no hay cuenta de demostración con rol " + rol);
        }
    }

    @Test
    void lasCuatroCredencialesDeDemostracion_puedenIniciarSesion() throws Exception {
        // Este es el criterio literal: «una credencial de demostración por cada uno
        // de los cuatro roles». El hash sembrado originalmente para las tres cuentas
        // de personal no correspondía a la contraseña documentada, de modo que tres
        // de las cuatro no podían entrar y nada lo detectaba.
        for (String correo : Arrays.asList(
                "admin@dentalcite.com",
                "recepcion@dentalcite.com",
                "dr.perez@dentalcite.com",
                "paciente@demo.com")) {

            mockMvc.perform(post("/api/v1/auth/login")
                    .contentType(MediaType.APPLICATION_JSON)
                    .content("{\"correo\": \"" + correo + "\", \"password\": \"Password123\"}"))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.token").isNotEmpty());
        }
    }

    @Test
    void laCuentaOdontologoDeDemostracion_resuelveASuRegistroDeOdontologo() {
        // Sin ficha ni fila en `odontologos`, esa cuenta no podía declarar su
        // horario ni sus bloqueos.
        Integer n = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM usuarios u
                JOIN odontologos o ON o.ficha_id = u.ficha_id
                WHERE u.correo = 'dr.perez@dentalcite.com' AND u.rol = 'ODONTOLOGO'
                """, Integer.class);
        assertEquals(1, n);

        Integer especialidades = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM odontologo_especialidad oe
                JOIN odontologos o ON o.id = oe.odontologo_id
                WHERE o.cop = 'COP-10001'
                """, Integer.class);
        assertTrue(especialidades != null && especialidades >= 1, "el odontólogo demo no tiene especialidades");
    }

    /**
     * El entorno tiene que arrancar con pacientes de verdad, no solo con el
     * catálogo. «De verdad» es lo que se comprueba —ficha sin registro de
     * odontólogo y sin cuenta—, porque el odontólogo también tiene ficha y
     * contarlas a secas daría en verde con siete odontólogos y ningún paciente,
     * que es exactamente la situación que `V22` vino a corregir. Sin credenciales
     * es además la forma que crea el alta presencial en el mostrador.
     */
    @Test
    void alArrancar_laSemillaTraePacientesYNoSoloFichasDeOdontologo() {
        for (String documento : PACIENTES_DEL_CASO) {
            Integer n = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                    FROM fichas f
                    WHERE f.documento = ?
                      AND f.nombres IS NOT NULL AND f.apellidos IS NOT NULL
                      AND NOT EXISTS (SELECT 1 FROM odontologos o WHERE o.ficha_id = f.id)
                      AND NOT EXISTS (SELECT 1 FROM usuarios u WHERE u.ficha_id = f.id)
                    """, Integer.class, documento);
            assertEquals(1, n == null ? -1 : n,
                    "falta el paciente de demostración con documento " + documento
                            + ", o dejó de ser una ficha de paciente sin cuenta");
        }

        // Dos comparten apellido a propósito: la búsqueda compara el apellido por
        // prefijo, y con un solo portador no se distingue «encontró a esta
        // persona» de «encontró a todas las que empiezan así».
        Integer camacho = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM fichas WHERE LOWER(apellidos) LIKE 'camacho%'", Integer.class);
        assertTrue(camacho != null && camacho >= 2,
                "la búsqueda por prefijo de apellido necesita más de un portador");
    }

    /**
     * Toda alta de paciente registra su consentimiento, y las fichas sembradas
     * representan altas: sin él, inspeccionar los consentimientos de la
     * demostración daba pacientes que nunca lo habían dado. Se cuenta por
     * documento, como el resto de la semilla, y la paciente de la cuenta de
     * demostración entra también.
     */
    @Test
    void alArrancar_cadaPacienteSembradoTieneSuConsentimiento() {
        for (String documento : PACIENTES_DEL_CASO) {
            assertTrue(consentimientosDe(documento) >= 1,
                    "el paciente de demostración con documento " + documento + " no tiene consentimiento");
        }
        assertTrue(consentimientosDe("40987654") >= 1,
                "la paciente de la cuenta de demostración no tiene consentimiento");
    }

    private int consentimientosDe(String documento) {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM consentimientos c
                JOIN fichas f ON f.id = c.ficha_id
                WHERE f.documento = ?
                """, Integer.class, documento);
        return n == null ? 0 : n;
    }

    @Test
    void alArrancar_losFeriadosCubrenElHorizonteDeReserva() {
        // El motor ofrecía el 9 de diciembre como un día más, y desde octubre los
        // noventa días de la reserva entran en un año sin ningún feriado.
        for (String fecha : List.of("2026-12-09", "2027-01-01", "2027-03-25", "2027-03-26")) {
            Integer n = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM feriados WHERE fecha = CAST(? AS date)", Integer.class, fecha);
            assertEquals(1, n == null ? -1 : n, "falta el feriado del " + fecha);
        }
    }

    /**
     * `V1` sembró las cuentas sin nombre y `V9` las bautizó con el trozo del correo
     * para poder declarar la columna NOT NULL. El efecto era que la cuenta
     * «paciente» y la ficha «Rosa Delgado» eran la misma persona sin que nada lo
     * dijera, justo lo que el administrador necesita cruzar entre «Cuentas de
     * acceso» y «Pacientes». Quien tiene ficha lleva además su mismo nombre.
     */
    @Test
    void lasCuentasDeDemostracion_llevanNombreDePersonaYNoElTrozoDelCorreo() {
        for (String correo : Arrays.asList(
                "admin@dentalcite.com",
                "recepcion@dentalcite.com",
                "dr.perez@dentalcite.com",
                "paciente@demo.com")) {

            Integer derivado = jdbcTemplate.queryForObject(
                    "SELECT COUNT(*) FROM usuarios WHERE correo = ? AND nombre = split_part(correo, '@', 1)",
                    Integer.class, correo);
            assertEquals(0, derivado == null ? -1 : derivado,
                    "la cuenta " + correo + " sigue llamándose como el trozo de su correo");
        }

        Integer cuadran = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM usuarios u
                JOIN fichas f ON f.id = u.ficha_id
                WHERE u.correo IN ('dr.perez@dentalcite.com', 'paciente@demo.com')
                  AND u.nombre = TRIM(f.nombres || ' ' || f.apellidos)
                """, Integer.class);
        assertEquals(2, cuadran == null ? -1 : cuadran,
                "la cuenta con ficha tiene que llamarse como su ficha: es el cruce que se demuestra");
    }

    /**
     * El odontólogo declara su horario, registra sus bloqueos, consulta su agenda
     * y cierra sus citas, y ninguna de esas cosas la hace quien no puede iniciar
     * sesión. Hasta `V23` solo Pérez tenía cuenta: para calcular la disponibilidad
     * bastaba el registro con su horario, así que seis de los siete dependían de
     * que recepción se lo llevara todo.
     *
     * <p>La comprobación es por **ficha**, que es el vínculo que sigue
     * `OdontologoOwnershipGuard`: una cuenta que no resuelva a su registro tiene
     * credenciales y ningún permiso sobre lo suyo.
     */
    @Test
    void alArrancar_cadaOdontologoDelCasoTieneCuentaQueResuelveASuRegistro() {
        for (String cop : COPS_DEL_CASO) {
            Integer n = jdbcTemplate.queryForObject("""
                    SELECT COUNT(*)
                    FROM odontologos o
                    JOIN usuarios u ON u.ficha_id = o.ficha_id
                    WHERE o.cop = ? AND u.rol = 'ODONTOLOGO' AND u.activo
                    """, Integer.class, cop);
            assertEquals(1, n == null ? -1 : n,
                    "el odontólogo " + cop + " no tiene cuenta activa que resuelva a su registro");
        }
    }

    /**
     * La agenda del odontólogo de demostración, que es lo último que le faltaba a
     * la semilla: sin citas suyas, «Mi agenda» sale vacía, la cola de cierre sale
     * vacía y su lista de pacientes también, porque quién es paciente suyo se
     * deduce de las citas.
     *
     * <p>Se comprueban las tres formas que sostienen esas pantallas por separado
     * —pasada con desenlace, confirmada ya vencida y confirmada por venir—, y no
     * un total: un {@code COUNT(*)} daría en verde con diez citas futuras y
     * ninguna atendida, que deja la ficha clínica sin historial.
     */
    @Test
    void alArrancar_elOdontologoDeDemostracionTieneAgendaEnLosTresTiempos() {
        assertTrue(citasDePerez("c.estado IN ('ATENDIDA', 'NO_ASISTIO')") > 0,
                "sin citas con desenlace, la ficha del paciente no tiene historial que enseñar");
        assertTrue(citasDePerez("c.estado = 'CONFIRMADA' AND c.fin < CURRENT_TIMESTAMP") > 0,
                "sin una confirmada ya vencida, la cola de «por cerrar» sale vacía");
        assertTrue(citasDePerez("c.estado = 'CONFIRMADA' AND c.inicio > CURRENT_TIMESTAMP") > 0,
                "sin citas por venir, «mi agenda» sale vacía");
    }

    /**
     * Y cada transición sembrada dejó su rastro, que es lo que la bitácora enseña.
     * El alta no lo deja —ninguna fila tiene estado anterior nulo—, igual que en la
     * aplicación.
     */
    @Test
    void alArrancar_lasCitasConDesenlaceTraenSuBitacora() {
        Integer sinRastro = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM citas c
                JOIN odontologos o ON o.id = c.odontologo_id AND o.cop = 'COP-10001'
                WHERE c.estado <> 'CONFIRMADA'
                  AND NOT EXISTS (SELECT 1 FROM citas_historial h WHERE h.cita_id = c.id)
                """, Integer.class);
        assertEquals(0, sinRastro == null ? -1 : sinRastro,
                "hay citas con desenlace sin ninguna transición registrada");
    }

    /**
     * Y de esas citas sale su lista de pacientes, que es el motivo de sembrarlas:
     * el odontólogo alcanza la ficha de quien ha tratado, y «haber tratado» se
     * acredita con una cita en cualquier estado menos cancelada.
     *
     * <p>Por eso se comprueba también el reverso: el paciente cuya única cita con
     * él está cancelada no cuenta. Sembrar uno así es lo que permite enseñar la
     * diferencia sin montarla a mano.
     */
    @Test
    void alArrancar_laAgendaDejaPacientesAlAlcanceDelOdontologo() {
        Integer suyos = jdbcTemplate.queryForObject("""
                SELECT COUNT(DISTINCT c.ficha_id)
                FROM citas c
                JOIN odontologos o ON o.id = c.odontologo_id AND o.cop = 'COP-10001'
                WHERE c.estado <> 'CANCELADA'
                """, Integer.class);
        assertTrue(suyos != null && suyos >= 4,
                "la semilla no deja pacientes suficientes en la lista del odontólogo");

        Integer soloCancelada = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM fichas f
                WHERE f.documento = '45110004'
                  AND NOT EXISTS (
                      SELECT 1 FROM citas c
                      JOIN odontologos o ON o.id = c.odontologo_id AND o.cop = 'COP-10001'
                      WHERE c.ficha_id = f.id AND c.estado <> 'CANCELADA')
                """, Integer.class);
        assertEquals(1, soloCancelada == null ? -1 : soloCancelada,
                "el paciente con la cita cancelada dejó de servir para enseñar que no cuenta");
    }

    /**
     * En la base recién creada de las pruebas esa migración no mueve nada de día, así
     * que pasar la suite no demostraría que coloca nada: aquí se envejece la agenda a
     * propósito y se vuelve a ejecutar el script, como le ocurre a una base de
     * trabajo. La transacción lo deshace todo al terminar.
     */
    @Test
    @Transactional
    void laAgendaEnvejecida_vuelveAColocarseAlrededorDeHoyYNoTocaLoHechoAMano() throws Exception {
        jdbcTemplate.update("""
                UPDATE citas c
                SET inicio = c.inicio - INTERVAL '60 days',
                    fin = c.fin - INTERVAL '60 days',
                    creado_en = c.creado_en - INTERVAL '60 days',
                    actualizado_en = c.actualizado_en - INTERVAL '60 days'
                FROM odontologos o
                WHERE o.id = c.odontologo_id AND o.cop = 'COP-10001'
                  AND c.creado_en = c.inicio - INTERVAL '10 days'
                """);
        jdbcTemplate.update("""
                UPDATE citas_historial h
                SET ocurrido_en = h.ocurrido_en - INTERVAL '60 days'
                FROM citas c
                JOIN odontologos o ON o.id = c.odontologo_id AND o.cop = 'COP-10001'
                WHERE c.id = h.cita_id AND c.creado_en = c.inicio - INTERVAL '10 days'
                """);
        assertEquals(0, citasDeLaSemilla("c.estado = 'CONFIRMADA' AND c.inicio > CURRENT_TIMESTAMP"),
                "la agenda envejecida no debería tener nada por venir");

        // Un paciente dado de baja: su cita sembrada no puede volver a la agenda.
        jdbcTemplate.update("""
                UPDATE fichas
                SET dado_de_baja_en = CURRENT_TIMESTAMP,
                    motivo_baja = 'Baja de prueba',
                    baja_por_usuario_id = (SELECT id FROM usuarios WHERE correo = 'admin@dentalcite.com')
                WHERE documento = '45110006'
                """);
        String inicioDelDadoDeBaja = """
                SELECT c.inicio FROM citas c JOIN fichas f ON f.id = c.ficha_id
                WHERE f.documento = '45110006'
                """;
        OffsetDateTime bajaAntes = jdbcTemplate.queryForObject(inicioDelDadoDeBaja, OffsetDateTime.class);

        // Una cita hecha a mano en la misma fecha: su creado_en no lleva la huella.
        jdbcTemplate.update("""
                INSERT INTO citas (codigo, ficha_id, odontologo_id, tratamiento_id, consultorio_id,
                                   inicio, fin, estado, creado_por_usuario_id)
                SELECT 'CIT-A-MANO', c.ficha_id, c.odontologo_id, c.tratamiento_id, c.consultorio_id,
                       c.inicio, c.fin, 'ATENDIDA', c.creado_por_usuario_id
                FROM citas c
                JOIN odontologos o ON o.id = c.odontologo_id AND o.cop = 'COP-10001'
                WHERE c.estado = 'ATENDIDA' AND c.creado_en = c.inicio - INTERVAL '10 days'
                LIMIT 1
                """);
        OffsetDateTime aManoAntes = jdbcTemplate.queryForObject(
                "SELECT inicio FROM citas WHERE codigo = 'CIT-A-MANO'", OffsetDateTime.class);

        jdbcTemplate.execute(new ClassPathResource(
                "db/migration/V30__agenda_de_demostracion_recolocada.sql").getContentAsString(StandardCharsets.UTF_8));

        assertTrue(citasDeLaSemilla("c.estado = 'CONFIRMADA' AND c.inicio > CURRENT_TIMESTAMP") > 0,
                "las citas por venir no volvieron al futuro");
        assertTrue(citasDeLaSemilla("c.estado = 'CONFIRMADA' AND c.fin < CURRENT_TIMESTAMP"
                        + " AND c.inicio > CURRENT_TIMESTAMP - INTERVAL '30 days'") > 0,
                "la cola de cierre debe quedar con una cita reciente");
        assertTrue(citasDeLaSemilla("c.estado = 'ATENDIDA' AND c.fin < CURRENT_TIMESTAMP"
                        + " AND c.inicio > CURRENT_TIMESTAMP - INTERVAL '30 days'") > 0,
                "el historial atendido debe quedar reciente y seguir en el pasado");
        assertEquals(aManoAntes, jdbcTemplate.queryForObject(
                "SELECT inicio FROM citas WHERE codigo = 'CIT-A-MANO'", OffsetDateTime.class),
                "una cita hecha a mano no se mueve");
        assertEquals(bajaAntes, jdbcTemplate.queryForObject(inicioDelDadoDeBaja, OffsetDateTime.class),
                "la cita de un paciente dado de baja no se mueve");

        Integer bitacoraFutura = jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM citas_historial WHERE ocurrido_en > CURRENT_TIMESTAMP", Integer.class);
        assertEquals(0, bitacoraFutura == null ? -1 : bitacoraFutura,
                "una transición no puede haber ocurrido en el futuro");
    }

    private int citasDeLaSemilla(String condicion) {
        return citasDePerez("c.creado_en = c.inicio - INTERVAL '10 days' AND " + condicion);
    }

    private int citasDePerez(String condicion) {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM citas c
                JOIN odontologos o ON o.id = c.odontologo_id AND o.cop = 'COP-10001'
                WHERE
                """ + condicion, Integer.class);
        return n == null ? 0 : n;
    }

    /**
     * El tratamiento en curso que se enseña: un plan activo con todo pendiente,
     * una cita del viernes para cerrar y otra el lunes. Las fechas son fijas, así
     * que se afirma sobre ellas y no sobre el reloj.
     */
    @Test
    void alArrancar_quedaUnTratamientoEnCursoListoParaCerrar() {
        assertEquals(List.of("2026-12-04", "2026-12-07"), citasConfirmadasDeDenisConPerez());
        assertEquals(5, sesionesPendientesDelPlanDeDenis());
    }

    /**
     * Reiniciar la demostración tiene que llevarse lo hecho desde la aplicación
     * con ese paciente, incluida una cita que ya ocupaba una sesión, y no tocar
     * a nadie más.
     */
    @Test
    @Transactional
    void reinicioDelTratamiento_trasUsarlo_vuelveAlPuntoDePartidaSinTocarAOtros() throws Exception {
        String deDenis = "(SELECT id FROM fichas WHERE nombres = 'Denis' AND apellidos = 'Cosi')";
        // Se cierra la cita del viernes y se abre un segundo plan.
        jdbcTemplate.update("UPDATE citas SET estado = 'ATENDIDA' WHERE ficha_id = " + deDenis
                + " AND inicio < TIMESTAMPTZ '2026-12-05 00:00-05'");
        jdbcTemplate.update("UPDATE plan_sesiones SET estado = 'ATENDIDA', cita_id ="
                + " (SELECT id FROM citas WHERE estado = 'ATENDIDA' AND ficha_id = " + deDenis + ")"
                + " WHERE numero = 1 AND plan_id IN (SELECT id FROM planes WHERE ficha_id = " + deDenis + ")");
        jdbcTemplate.update("INSERT INTO planes (ficha_id, tratamiento_id, odontologo_id, sesiones_previstas)"
                + " SELECT " + deDenis + ", t.id, o.id, 4 FROM tratamientos t, odontologos o"
                + " WHERE t.codigo = 'TRT-001' AND o.cop = 'COP-10001'");
        String citasAjenas = "SELECT COUNT(*) FROM citas WHERE ficha_id <> " + deDenis;
        Integer ajenasAntes = jdbcTemplate.queryForObject(citasAjenas, Integer.class);

        jdbcTemplate.execute(new ClassPathResource(
                "db/migration/V32__reinicio_del_tratamiento_de_demostracion.sql")
                .getContentAsString(StandardCharsets.UTF_8));

        assertEquals(List.of("2026-12-04", "2026-12-07"), citasConfirmadasDeDenisConPerez());
        assertEquals(5, sesionesPendientesDelPlanDeDenis());
        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM planes WHERE ficha_id = " + deDenis, Integer.class));
        assertEquals(2, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM citas WHERE ficha_id = " + deDenis, Integer.class));
        assertEquals(ajenasAntes, jdbcTemplate.queryForObject(citasAjenas, Integer.class));
    }

    /**
     * En la base desplegada la persona ya existe con su propio documento: la
     * semilla tiene que colgar de esa ficha, no crear otra, y esquivar la hora
     * que alguien haya reservado a mano.
     */
    @Test
    @Transactional
    void tratamientoEnCurso_conElPacienteYaRegistrado_usaSuFichaYEsquivaLoReservado() throws Exception {
        // Se deshace lo sembrado y se deja a la persona como tras registrarse.
        jdbcTemplate.update("DELETE FROM planes WHERE ficha_id IN"
                + " (SELECT id FROM fichas WHERE documento = '45110007')");
        jdbcTemplate.update("DELETE FROM citas WHERE ficha_id IN"
                + " (SELECT id FROM fichas WHERE documento = '45110007')");
        jdbcTemplate.update("UPDATE fichas SET documento = '70000001' WHERE documento = '45110007'");

        // Otro paciente ocupa las 11:00 del lunes.
        jdbcTemplate.update("""
                INSERT INTO citas (codigo, ficha_id, odontologo_id, tratamiento_id, consultorio_id,
                                   inicio, fin, estado)
                SELECT 'CIT-OCUPA', f.id, o.id, t.id, c.id,
                       TIMESTAMPTZ '2026-12-07 11:00-05', TIMESTAMPTZ '2026-12-07 11:30-05', 'CONFIRMADA'
                FROM fichas f, odontologos o, tratamientos t, consultorios c
                WHERE f.documento = '45110002' AND o.cop = 'COP-10001'
                  AND t.codigo = 'TRT-001' AND c.nombre = 'Consultorio 3'
                """);

        String script = new ClassPathResource("db/migration/V31__tratamiento_en_curso_de_demostracion.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        jdbcTemplate.execute(script);
        jdbcTemplate.execute(script);

        assertEquals(1, jdbcTemplate.queryForObject(
                "SELECT COUNT(*) FROM fichas WHERE nombres = 'Denis' AND apellidos = 'Cosi'", Integer.class));
        assertEquals(List.of("2026-12-04", "2026-12-07"), citasConfirmadasDeDenisConPerez(),
                "ejecutarlo dos veces no puede duplicar citas");
        assertEquals(4, sesionesPendientesDelPlanDeDenis());
        assertEquals(0, jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM citas c JOIN fichas f ON f.id = c.ficha_id
                WHERE f.documento = '70000001'
                  AND c.inicio < TIMESTAMPTZ '2026-12-07 11:30-05'
                  AND c.fin > TIMESTAMPTZ '2026-12-07 11:00-05'
                """, Integer.class), "la hora ya reservada se respeta");
    }

    private List<String> citasConfirmadasDeDenisConPerez() {
        return jdbcTemplate.queryForList("""
                SELECT ((c.inicio AT TIME ZONE 'America/Lima')::date)::text
                FROM citas c
                JOIN fichas f ON f.id = c.ficha_id
                JOIN odontologos o ON o.id = c.odontologo_id AND o.cop = 'COP-10001'
                WHERE f.nombres = 'Denis' AND f.apellidos = 'Cosi' AND c.estado = 'CONFIRMADA'
                ORDER BY c.inicio
                """, String.class);
    }

    private int sesionesPendientesDelPlanDeDenis() {
        Integer n = jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM plan_sesiones s
                JOIN planes p ON p.id = s.plan_id AND p.activo
                JOIN fichas f ON f.id = p.ficha_id
                WHERE f.nombres = 'Denis' AND f.apellidos = 'Cosi' AND s.estado = 'PENDIENTE'
                """, Integer.class);
        return n == null ? 0 : n;
    }

    /**
     * El plan a una cita de completarse: tres sesiones ya ocupadas, en orden, y
     * una cita terminada del mismo tratamiento esperando su cierre.
     */
    @Test
    void alArrancar_quedaUnPlanAUnaCitaDeTerminar() {
        String plan = """
                FROM planes p
                JOIN fichas f ON f.id = p.ficha_id AND f.documento = '40987654'
                JOIN tratamientos t ON t.id = p.tratamiento_id AND t.codigo = 'TRT-003'
                JOIN plan_sesiones s ON s.plan_id = p.id
                WHERE p.activo
                """;
        assertEquals(List.of("CERRADA", "CERRADA", "CERRADA", "PENDIENTE"),
                jdbcTemplate.queryForList("SELECT s.estado " + plan + " ORDER BY s.numero", String.class));
        // Cada sesión cerrada dice qué cuidados seguir y cuándo volver.
        assertEquals(List.of("2026-11-20", "2026-11-27", "2026-12-04"), jdbcTemplate.queryForList(
                "SELECT s.proximo_control::text " + plan + " AND s.estado = 'CERRADA' ORDER BY s.numero",
                String.class));
        assertEquals(List.of(2, 1, 2), jdbcTemplate.queryForList(
                "SELECT (SELECT COUNT(*) FROM plan_sesion_recomendaciones x WHERE x.sesion_id = s.id)::int "
                        + plan + " AND s.estado = 'CERRADA' ORDER BY s.numero", Integer.class));
        assertEquals(1, jdbcTemplate.queryForObject("""
                SELECT COUNT(*)
                FROM citas c
                JOIN fichas f ON f.id = c.ficha_id AND f.documento = '40987654'
                JOIN tratamientos t ON t.id = c.tratamiento_id AND t.codigo = 'TRT-003'
                WHERE c.estado = 'CONFIRMADA'
                  AND (c.inicio AT TIME ZONE 'America/Lima')::date = DATE '2026-12-04'
                """, Integer.class));
    }

    /**
     * Cerradas las citas desde la aplicación, el reinicio devuelve los dos
     * tratamientos al punto de partida y de Rosa solo se lleva la ortodoncia.
     */
    @Test
    @Transactional
    void reinicioDeLosTratamientosPorCerrar_trasCerrarLasCitas_lasDejaOtraVezPendientes() throws Exception {
        String deRosa = "(SELECT id FROM fichas WHERE documento = '40987654')";
        String ortodoncia = "(SELECT id FROM tratamientos WHERE codigo = 'TRT-003')";
        jdbcTemplate.update("UPDATE citas SET estado = 'ATENDIDA' WHERE estado = 'CONFIRMADA'"
                + " AND (inicio AT TIME ZONE 'America/Lima')::date = DATE '2026-12-04'");
        jdbcTemplate.update("UPDATE plan_sesiones s SET estado = 'ATENDIDA', cita_id = c.id"
                + " FROM planes p, citas c WHERE s.plan_id = p.id AND s.numero = 4"
                + " AND p.ficha_id = " + deRosa + " AND c.ficha_id = p.ficha_id"
                + " AND c.tratamiento_id = p.tratamiento_id AND p.tratamiento_id = " + ortodoncia
                + " AND (c.inicio AT TIME ZONE 'America/Lima')::date = DATE '2026-12-04'");
        String otrasDeRosa = "SELECT COUNT(*) FROM citas WHERE ficha_id = " + deRosa
                + " AND tratamiento_id <> " + ortodoncia;
        Integer otrasAntes = jdbcTemplate.queryForObject(otrasDeRosa, Integer.class);

        jdbcTemplate.execute(new ClassPathResource(
                "db/migration/V34__reinicio_de_los_tratamientos_por_cerrar.sql")
                .getContentAsString(StandardCharsets.UTF_8));

        assertEquals(List.of("2026-12-04", "2026-12-07"), citasConfirmadasDeDenisConPerez());
        assertEquals(5, sesionesPendientesDelPlanDeDenis());
        alArrancar_quedaUnPlanAUnaCitaDeTerminar();
        assertEquals(otrasAntes, jdbcTemplate.queryForObject(otrasDeRosa, Integer.class));
    }

    /**
     * Y esas cuentas entran con la contraseña documentada, como las cuatro de
     * `V8`: una credencial sembrada que no puede iniciar sesión es justo el fallo
     * que `V8` vino a corregir, y nada lo detectaba.
     */
    @Test
    void lasCuentasDeLosOdontologos_puedenIniciarSesion() throws Exception {
        String correo = jdbcTemplate.queryForObject("""
                SELECT u.correo
                FROM odontologos o
                JOIN usuarios u ON u.ficha_id = o.ficha_id
                WHERE o.cop = 'COP-10007'
                """, String.class);

        mockMvc.perform(post("/api/v1/auth/login")
                .contentType(MediaType.APPLICATION_JSON)
                .content("{\"correo\": \"" + correo + "\", \"password\": \"Password123\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.token").isNotEmpty());
    }

    // ---------------------------------------------------------------- Flyway

    @Test
    void flyway_alVolverAMigrar_noReaplicaNadaYDejaLaMismaVersion() {
        // «cuando se levante dos veces seguidas, entonces Flyway aplicará las
        // migraciones una sola vez y dejará el esquema en la misma versión».
        String versionAntes = flyway.info().current().getVersion().getVersion();

        MigrateResult segundaPasada = flyway.migrate();

        assertEquals(0, segundaPasada.migrationsExecuted,
                "una segunda migración no debe ejecutar ninguna migración");
        assertEquals(versionAntes, flyway.info().current().getVersion().getVersion());
    }

    @Test
    void flyway_todasLasMigracionesEstanAplicadasYNingunaConChecksumRoto() {
        for (MigrationInfo info : flyway.info().all()) {
            assertEquals(MigrationState.SUCCESS, info.getState(),
                    "la migración " + info.getVersion() + " no está aplicada correctamente");
        }
    }

    // ---------------------------------------------------------------- UTC

    @Test
    void laJvmCorreEnUtc() {
        assertEquals(ZoneOffset.UTC, TimeZone.getDefault().toZoneId().normalized());
    }

    @Test
    void limaNoAplicaHorarioDeVerano_elDesplazamientoEsFijoTodoElAno() {
        // «Perú no aplica horario de verano, de modo que la conversión entre
        // la hora local y el instante persistido en UTC es una traslación fija».
        ZoneOffset enero = LIMA.getRules().getOffset(LocalDateTime.of(2026, 1, 15, 12, 0));
        ZoneOffset julio = LIMA.getRules().getOffset(LocalDateTime.of(2026, 7, 15, 12, 0));

        assertEquals(ZoneOffset.ofHours(-5), enero);
        assertEquals(ZoneOffset.ofHours(-5), julio);
    }

    @Test
    void unaFechaLocalDeLima_sePersisteComoElMismoInstanteEnUtc() {
        // 2026-07-15 09:00 en Lima es 2026-07-15 14:00 UTC.
        OffsetDateTime inicioLima = LocalDateTime.of(2026, 7, 15, 9, 0).atZone(LIMA).toOffsetDateTime();
        OffsetDateTime finLima = inicioLima.plusHours(2);

        // La tabla exige odontólogo o consultorio (CHECK bloqueo_al_menos_uno).
        Bloqueo guardado = bloqueoRepository.save(Bloqueo.builder()
                .motivo("Prueba de frontera horaria")
                .consultorio(consultorioRepository.findAll().get(0))
                .fechaInicio(inicioLima)
                .fechaFin(finLima)
                .build());

        Instant esperado = LocalDateTime.of(2026, 7, 15, 14, 0).toInstant(ZoneOffset.UTC);

        // El instante persistido es el mismo, se lea desde JPA...
        Bloqueo releido = bloqueoRepository.findById(guardado.getId()).orElseThrow();
        assertEquals(esperado, releido.getFechaInicio().toInstant());

        // ...o directamente desde la columna TIMESTAMPTZ.
        Instant enBaseDeDatos = jdbcTemplate.queryForObject(
                "SELECT fecha_inicio FROM bloqueos WHERE id = ?",
                (rs, n) -> rs.getObject("fecha_inicio", OffsetDateTime.class).toInstant(),
                guardado.getId());
        assertEquals(esperado, enBaseDeDatos);

        bloqueoRepository.deleteById(guardado.getId());
    }

    @Test
    void unaFechaDeEneroYUnaDeJulio_seTrasladanConElMismoDesplazamiento() {
        // La misma hora local en invierno y en verano austral debe separarse
        // exactamente 5 horas del instante UTC en ambos casos: sin salto estacional.
        OffsetDateTime enero = LocalDateTime.of(2026, 1, 20, 8, 30).atZone(LIMA).toOffsetDateTime();
        OffsetDateTime julio = LocalDateTime.of(2026, 7, 20, 8, 30).atZone(LIMA).toOffsetDateTime();

        assertEquals(LocalDateTime.of(2026, 1, 20, 13, 30).toInstant(ZoneOffset.UTC), enero.toInstant());
        assertEquals(LocalDateTime.of(2026, 7, 20, 13, 30).toInstant(ZoneOffset.UTC), julio.toInstant());
    }
}
