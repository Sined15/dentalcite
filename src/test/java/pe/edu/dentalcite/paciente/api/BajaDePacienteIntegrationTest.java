package pe.edu.dentalcite.paciente.api;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import org.springframework.test.web.servlet.setup.MockMvcBuilders;
import org.springframework.web.context.WebApplicationContext;
import pe.edu.dentalcite.TestcontainersConfiguration;
import pe.edu.dentalcite.auth.service.JwtService;
import pe.edu.dentalcite.cita.domain.Cita;
import pe.edu.dentalcite.cita.repository.CitaRepository;
import pe.edu.dentalcite.consultorio.domain.Consultorio;
import pe.edu.dentalcite.consultorio.repository.ConsultorioRepository;
import pe.edu.dentalcite.especialidad.domain.Especialidad;
import pe.edu.dentalcite.especialidad.repository.EspecialidadRepository;
import pe.edu.dentalcite.ficha.domain.Ficha;
import pe.edu.dentalcite.ficha.repository.FichaRepository;
import pe.edu.dentalcite.odontologo.domain.Odontologo;
import pe.edu.dentalcite.odontologo.repository.OdontologoRepository;
import pe.edu.dentalcite.plan.domain.Plan;
import pe.edu.dentalcite.plan.repository.PlanRepository;
import pe.edu.dentalcite.tratamiento.domain.Tratamiento;
import pe.edu.dentalcite.tratamiento.repository.TratamientoRepository;
import pe.edu.dentalcite.usuario.domain.Usuario;
import pe.edu.dentalcite.usuario.repository.UsuarioRepository;

import java.time.OffsetDateTime;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;

import static org.hamcrest.Matchers.containsString;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.security.test.web.servlet.setup.SecurityMockMvcConfigurers.springSecurity;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.patch;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

/**
 * La baja, la reactivación y el borrado contra PostgreSQL real, con las transacciones
 * confirmadas de verdad: lo que se comprueba es lo que queda en la base al terminar.
 */
@SpringBootTest
@ActiveProfiles("test")
@Import(TestcontainersConfiguration.class)
class BajaDePacienteIntegrationTest {

    private static final String CLAVE = "Clave-del-titular1";

    private MockMvc mockMvc;

    @Autowired private WebApplicationContext context;
    @Autowired private JwtService jwtService;
    @Autowired private PasswordEncoder passwordEncoder;
    @Autowired private UsuarioRepository usuarioRepository;
    @Autowired private FichaRepository fichaRepository;
    @Autowired private OdontologoRepository odontologoRepository;
    @Autowired private EspecialidadRepository especialidadRepository;
    @Autowired private TratamientoRepository tratamientoRepository;
    @Autowired private ConsultorioRepository consultorioRepository;
    @Autowired private CitaRepository citaRepository;
    @Autowired private PlanRepository planRepository;

    private String sufijo;
    private Especialidad especialidad;
    private Tratamiento tratamiento;
    private Consultorio consultorio;
    private Ficha fichaOdontologo;
    private Odontologo odontologo;
    private Ficha fichaPaciente;
    private Usuario cuentaPaciente;
    private UUID administradorId;

    private final List<UUID> citas = new ArrayList<>();
    private final List<UUID> planes = new ArrayList<>();

    @BeforeEach
    void setUp() {
        mockMvc = MockMvcBuilders.webAppContextSetup(context).apply(springSecurity()).build();

        sufijo = UUID.randomUUID().toString().substring(0, 8);
        especialidad = especialidadRepository.save(Especialidad.builder()
                .id(UUID.randomUUID()).nombre("BAJA-" + sufijo).activo(true).build());
        tratamiento = tratamientoRepository.save(Tratamiento.builder()
                .id(UUID.randomUUID()).codigo("TB-" + sufijo).nombre("Ortodoncia " + sufijo)
                .duracionMinutos(30).especialidad(especialidad).activo(true).build());
        consultorio = consultorioRepository.save(Consultorio.builder()
                .id(UUID.randomUUID()).nombre("Sala de baja " + sufijo).inoperativo(false).build());

        fichaOdontologo = nuevaFicha("Luis", "Paredes" + sufijo);
        odontologo = odontologoRepository.save(Odontologo.builder()
                .id(UUID.randomUUID()).cop("COP-" + sufijo)
                .nombres("Luis").apellidos("Paredes")
                .ficha(fichaOdontologo).activo(true)
                .especialidades(new HashSet<>(Set.of(especialidad))).build());

        fichaPaciente = nuevaFicha("Alicia", "Mendoza" + sufijo);
        cuentaPaciente = usuarioRepository.save(Usuario.builder()
                .nombre("Alicia Mendoza").correo("baja-" + sufijo + "@demo.com")
                .contrasenaHash(passwordEncoder.encode(CLAVE))
                .rol("PACIENTE").activo(true).ficha(fichaPaciente).build());

        administradorId = usuarioRepository.findByCorreo("admin@dentalcite.com").orElseThrow().getId();
    }

    @AfterEach
    void tearDown() {
        planes.forEach(planRepository::deleteById);
        citas.forEach(citaRepository::deleteById);
        // La ficha antes que su cuenta, porque la baja puede nombrarla como responsable.
        fichaRepository.findById(fichaPaciente.getId()).ifPresent(fichaRepository::delete);
        usuarioRepository.findById(cuentaPaciente.getId()).ifPresent(usuarioRepository::delete);
        odontologoRepository.deleteById(odontologo.getId());
        fichaRepository.deleteById(fichaOdontologo.getId());
        tratamientoRepository.deleteById(tratamiento.getId());
        consultorioRepository.deleteById(consultorio.getId());
        especialidadRepository.deleteById(especialidad.getId());
    }

    private Ficha nuevaFicha(String nombres, String apellidos) {
        return fichaRepository.save(Ficha.builder()
                .numeroHistoria(String.format("HC-%05d", fichaRepository.getNextHistoriaClinica()))
                .tipoDocumento("DNI")
                .documento(String.valueOf(ThreadLocalRandom.current().nextInt(10_000_000, 100_000_000)))
                .nombres(nombres).apellidos(apellidos).build());
    }

    private Cita nuevaCita(int dias, String estado) {
        OffsetDateTime inicio = OffsetDateTime.now().plusDays(dias)
                .withHour(10).withMinute(0).withSecond(0).withNano(0);
        Cita cita = citaRepository.save(Cita.builder()
                .codigo(String.format("CIT-%06d", citaRepository.getNextCodigoCita()))
                .ficha(fichaPaciente).odontologo(odontologo).consultorio(consultorio).tratamiento(tratamiento)
                .inicio(inicio).fin(inicio.plusMinutes(30)).estado(estado)
                .build());
        citas.add(cita.getId());
        return cita;
    }

    private UUID nuevoPlan() {
        Plan plan = Plan.builder()
                .ficha(fichaPaciente).tratamiento(tratamiento).odontologo(odontologo)
                .sesionesPrevistas(3).activo(true).build();
        plan.generarSesiones();
        UUID id = planRepository.save(plan).getId();
        planes.add(id);
        return id;
    }

    private MockHttpServletRequestBuilder comoAdministrador(MockHttpServletRequestBuilder peticion) {
        return peticion.with(user(administradorId.toString())
                .authorities(new SimpleGrantedAuthority("SCOPE_ADMINISTRADOR")));
    }

    private MockHttpServletRequestBuilder como(String rol, MockHttpServletRequestBuilder peticion) {
        return peticion.with(user(administradorId.toString())
                .authorities(new SimpleGrantedAuthority("SCOPE_" + rol)));
    }

    private static MockHttpServletRequestBuilder baja(UUID fichaId, String json) {
        return patch("/api/v1/pacientes/" + fichaId + "/baja")
                .contentType(MediaType.APPLICATION_JSON).content(json);
    }

    private static String cuerpoDeAdministrador() {
        return "{\"motivo\":\"Alta duplicada\"}";
    }

    private void darDeBajaComoAdministrador() throws Exception {
        mockMvc.perform(comoAdministrador(baja(fichaPaciente.getId(), cuerpoDeAdministrador())))
                .andExpect(status().isNoContent());
    }

    private String login() throws Exception {
        return """
                {"correo":"%s","password":"%s"}
                """.formatted(cuentaPaciente.getCorreo(), CLAVE);
    }

    // ------------------------------------------------------------------
    // Efectos de la baja
    // ------------------------------------------------------------------

    @Test
    void baja_cancelaLaCitaFuturaYDejaLaVencidaParaSuCierre() throws Exception {
        UUID futura = nuevaCita(20, Cita.ESTADO_CONFIRMADA).getId();
        UUID vencida = nuevaCita(-2, Cita.ESTADO_CONFIRMADA).getId();

        darDeBajaComoAdministrador();

        assertEquals(Cita.ESTADO_CANCELADA, citaRepository.findById(futura).orElseThrow().getEstado());
        assertEquals(Cita.ESTADO_CONFIRMADA, citaRepository.findById(vencida).orElseThrow().getEstado());
    }

    @Test
    void baja_cancelaAunqueFaltenMenosDeVeinticuatroHoras() throws Exception {
        Cita proxima = nuevaCita(0, Cita.ESTADO_CONFIRMADA);
        OffsetDateTime inicio = OffsetDateTime.now().plusHours(3).withNano(0);
        proxima.setInicio(inicio);
        proxima.setFin(inicio.plusMinutes(30));
        citaRepository.save(proxima);

        darDeBajaComoAdministrador();

        assertEquals(Cita.ESTADO_CANCELADA, citaRepository.findById(proxima.getId()).orElseThrow().getEstado());
    }

    @Test
    void baja_liberaLaFranjaParaOtraReserva() throws Exception {
        Cita ocupada = nuevaCita(20, Cita.ESTADO_CONFIRMADA);

        darDeBajaComoAdministrador();

        // Las exclusiones de la base son parciales sobre las confirmadas: si la franja
        // no hubiera quedado libre, este INSERT lo rechazaría.
        Cita otra = citaRepository.save(Cita.builder()
                .codigo(String.format("CIT-%06d", citaRepository.getNextCodigoCita()))
                .ficha(fichaPaciente).odontologo(odontologo).consultorio(consultorio).tratamiento(tratamiento)
                .inicio(ocupada.getInicio()).fin(ocupada.getFin()).estado(Cita.ESTADO_CONFIRMADA)
                .build());
        citas.add(otra.getId());
    }

    @Test
    void baja_suspendeElPlanActivo() throws Exception {
        UUID plan = nuevoPlan();

        darDeBajaComoAdministrador();

        assertFalse(planRepository.findById(plan).orElseThrow().getActivo());
    }

    @Test
    void baja_expulsaAlPaciente_suTokenDa401YElLoginFalla() throws Exception {
        String bearer = "Bearer " + jwtService.generateToken(cuentaPaciente);
        mockMvc.perform(get("/api/v1/usuarios/me").header("Authorization", bearer))
                .andExpect(status().isOk());

        mockMvc.perform(baja(fichaPaciente.getId(),
                        "{\"motivo\":\"Me mudo\",\"contrasena\":\"" + CLAVE + "\"}")
                        .header("Authorization", bearer))
                .andExpect(status().isNoContent());

        mockMvc.perform(get("/api/v1/usuarios/me").header("Authorization", bearer))
                .andExpect(status().isUnauthorized());
        int alEntrar = mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(login()))
                .andReturn().getResponse().getStatus();
        assertTrue(alEntrar >= 400, "una cuenta dada de baja no puede iniciar sesión, y dio " + alEntrar);
    }

    @Test
    void baja_conContrasenaIncorrecta_retorna400YNoTocaNada() throws Exception {
        String bearer = "Bearer " + jwtService.generateToken(cuentaPaciente);

        mockMvc.perform(baja(fichaPaciente.getId(), "{\"motivo\":\"Me mudo\",\"contrasena\":\"otra\"}")
                        .header("Authorization", bearer))
                .andExpect(status().isBadRequest());

        assertFalse(fichaRepository.findById(fichaPaciente.getId()).orElseThrow().estaDadaDeBaja());
    }

    @Test
    void baja_sinMotivo_retorna400() throws Exception {
        mockMvc.perform(comoAdministrador(baja(fichaPaciente.getId(), "{\"motivo\":\"  \"}")))
                .andExpect(status().isBadRequest());
    }

    @Test
    void baja_dosVeces_laSegundaRetornaConflict() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(comoAdministrador(baja(fichaPaciente.getId(), cuerpoDeAdministrador())))
                .andExpect(status().isConflict());
    }

    @Test
    void baja_deUnaFichaInexistente_retorna404AlAdministrador() throws Exception {
        mockMvc.perform(comoAdministrador(baja(UUID.randomUUID(), cuerpoDeAdministrador())))
                .andExpect(status().isNotFound());
    }

    @Test
    void baja_deLaFichaDeUnOdontologo_retorna404() throws Exception {
        mockMvc.perform(comoAdministrador(baja(fichaOdontologo.getId(), cuerpoDeAdministrador())))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------
    // Después de la baja
    // ------------------------------------------------------------------

    private String listado(String rol, boolean incluirBajas) throws Exception {
        return mockMvc.perform(como(rol, get("/api/v1/pacientes")
                        .param("q", fichaPaciente.getDocumento())
                        .param("incluirBajas", String.valueOf(incluirBajas))))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString();
    }

    @Test
    void listado_excluyeLaBajaYSuRecuentoLoRefleja() throws Exception {
        assertTrue(listado("RECEPCIONISTA", false).contains("\"totalElements\":1"));

        darDeBajaComoAdministrador();

        assertTrue(listado("RECEPCIONISTA", false).contains("\"totalElements\":0"));
    }

    @Test
    void listado_conIncluirBajas_soloLoAtiendeParaElAdministrador() throws Exception {
        darDeBajaComoAdministrador();

        assertTrue(listado("ADMINISTRADOR", true).contains("\"dadoDeBaja\":true"));
        assertTrue(listado("RECEPCIONISTA", true).contains("\"totalElements\":0"));
    }

    @Test
    void ficha_sigueLegibleConSuMarca_yElMotivoSoloParaElAdministrador() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(comoAdministrador(get("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dadoDeBaja").value(true))
                .andExpect(jsonPath("$.motivoBaja").value("Alta duplicada"));

        mockMvc.perform(como("RECEPCIONISTA", get("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.dadoDeBaja").value(true))
                .andExpect(jsonPath("$.motivoBaja").doesNotExist());
    }

    @Test
    void edicion_deUnaBaja_retornaConflict() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(como("RECEPCIONISTA", put("/api/v1/pacientes/" + fichaPaciente.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"nombres\":\"Alicia\",\"apellidos\":\"Mendoza\"}"))
                .andExpect(status().isConflict());
    }

    @Test
    void altaConElMismoDocumento_retornaConflictRemitiendoALaReactivacion() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(como("RECEPCIONISTA", post("/api/v1/pacientes"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"nombres":"Alicia","apellidos":"Mendoza","tipoDocumento":"DNI",
                                 "documento":"%s","consentimientoAceptado":true,"versionConsentimiento":"1.0"}
                                """.formatted(fichaPaciente.getDocumento())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("dado de baja")));
    }

    @Test
    void reservaEnSuNombre_retornaConflict() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(como("RECEPCIONISTA", post("/api/v1/citas"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"pacienteId":"%s","tratamientoId":"%s","odontologoId":"%s",
                                 "fecha":"%s","hora":"10:00:00"}
                                """.formatted(fichaPaciente.getId(), tratamiento.getId(), odontologo.getId(),
                                OffsetDateTime.now().plusDays(10).toLocalDate())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("dado de baja")));
    }

    @Test
    void planNuevo_retornaConflict() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(comoAdministrador(post("/api/v1/planes"))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"pacienteId":"%s","tratamientoId":"%s","odontologoId":"%s","sesionesPrevistas":3}
                                """.formatted(fichaPaciente.getId(), tratamiento.getId(), odontologo.getId())))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("dado de baja")));
    }

    @Test
    void registroEnElPortalConSuDocumento_retornaConflict() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(post("/api/v1/auth/registro")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("""
                                {"nombres":"Alicia","apellidos":"Mendoza","tipoDocumento":"DNI","documento":"%s",
                                 "correo":"vuelve-%s@demo.com","password":"%s",
                                 "consentimientoAceptado":true,"versionConsentimiento":"1.0"}
                                """.formatted(fichaPaciente.getDocumento(), sufijo, CLAVE)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.message").value(containsString("dado de baja")));
    }

    @Test
    void activarSuCuentaDesdeUsuarios_retornaConflict() throws Exception {
        darDeBajaComoAdministrador();

        mockMvc.perform(comoAdministrador(patch("/api/v1/usuarios/" + cuentaPaciente.getId()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"activo\":true}"))
                .andExpect(status().isConflict());
    }

    // ------------------------------------------------------------------
    // Reactivación
    // ------------------------------------------------------------------

    @Test
    void reactivar_devuelveElAccesoPeroNoLasCitas() throws Exception {
        UUID futura = nuevaCita(20, Cita.ESTADO_CONFIRMADA).getId();
        darDeBajaComoAdministrador();

        mockMvc.perform(comoAdministrador(patch("/api/v1/pacientes/" + fichaPaciente.getId() + "/reactivar")))
                .andExpect(status().isNoContent());

        assertFalse(fichaRepository.findById(fichaPaciente.getId()).orElseThrow().estaDadaDeBaja());
        assertEquals(Cita.ESTADO_CANCELADA, citaRepository.findById(futura).orElseThrow().getEstado());
        mockMvc.perform(post("/api/v1/auth/login")
                        .contentType(MediaType.APPLICATION_JSON).content(login()))
                .andExpect(status().isOk());
    }

    // ------------------------------------------------------------------
    // Borrado físico
    // ------------------------------------------------------------------

    @Test
    void eliminar_sinHistorial_borraLaFichaYSuCuentaSinDejarlaHuerfana() throws Exception {
        mockMvc.perform(comoAdministrador(delete("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(status().isNoContent());

        assertFalse(fichaRepository.existsById(fichaPaciente.getId()));
        assertFalse(usuarioRepository.existsById(cuentaPaciente.getId()));
    }

    @Test
    void eliminar_trasDarseDeBajaElPropioPaciente_tambienFunciona() throws Exception {
        // Aquí la ficha nombra a su cuenta como responsable: el orden de los borrados importa.
        String bearer = "Bearer " + jwtService.generateToken(cuentaPaciente);
        mockMvc.perform(baja(fichaPaciente.getId(),
                        "{\"motivo\":\"Me mudo\",\"contrasena\":\"" + CLAVE + "\"}")
                        .header("Authorization", bearer))
                .andExpect(status().isNoContent());

        mockMvc.perform(comoAdministrador(delete("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(status().isNoContent());

        assertFalse(fichaRepository.existsById(fichaPaciente.getId()));
        assertFalse(usuarioRepository.existsById(cuentaPaciente.getId()));
    }

    @Test
    void eliminar_conCitas_retornaConflictYConservaTodo() throws Exception {
        nuevaCita(20, Cita.ESTADO_CANCELADA);

        mockMvc.perform(comoAdministrador(delete("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(status().isConflict());

        assertTrue(fichaRepository.existsById(fichaPaciente.getId()));
        assertTrue(usuarioRepository.existsById(cuentaPaciente.getId()));
    }

    @Test
    void eliminar_conPlanes_retornaConflict() throws Exception {
        nuevoPlan();

        mockMvc.perform(comoAdministrador(delete("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(status().isConflict());
    }

    @Test
    void detalle_diceSiEsEliminable() throws Exception {
        mockMvc.perform(comoAdministrador(get("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(jsonPath("$.eliminable").value(true));

        nuevaCita(20, Cita.ESTADO_CONFIRMADA);

        mockMvc.perform(comoAdministrador(get("/api/v1/pacientes/" + fichaPaciente.getId())))
                .andExpect(jsonPath("$.eliminable").value(false));
    }
}
