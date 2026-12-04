package pe.edu.dentalcite.paciente.service;

import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.extension.ExtendWith;
import org.mockito.Mock;
import org.mockito.junit.jupiter.MockitoExtension;
import org.mockito.junit.jupiter.MockitoSettings;
import org.mockito.quality.Strictness;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.authority.SimpleGrantedAuthority;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.web.server.ResponseStatusException;
import pe.edu.dentalcite.auth.service.TokenRevocationCache;
import pe.edu.dentalcite.cita.domain.Cita;
import pe.edu.dentalcite.cita.repository.CitaRepository;
import pe.edu.dentalcite.cita.service.CancelacionService;
import pe.edu.dentalcite.common.exception.ResourceNotFoundException;
import pe.edu.dentalcite.ficha.domain.Ficha;
import pe.edu.dentalcite.ficha.repository.FichaRepository;
import pe.edu.dentalcite.odontologo.repository.OdontologoRepository;
import pe.edu.dentalcite.paciente.api.dto.BajaPacienteRequestDTO;
import pe.edu.dentalcite.plan.domain.Plan;
import pe.edu.dentalcite.plan.repository.PlanRepository;
import pe.edu.dentalcite.usuario.domain.Usuario;
import pe.edu.dentalcite.usuario.repository.UsuarioRepository;

import java.time.OffsetDateTime;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNull;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;
import static org.mockito.ArgumentMatchers.any;
import static org.mockito.ArgumentMatchers.eq;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.inOrder;
import static org.mockito.Mockito.never;
import static org.mockito.Mockito.verify;
import static org.mockito.Mockito.when;

@ExtendWith(MockitoExtension.class)
@MockitoSettings(strictness = Strictness.LENIENT)
class BajaDePacienteTest {

    private static final String CLAVE = "Clave-del-titular1";
    private static final String HASH = "hash-de-la-clave";

    @Mock private FichaRepository fichaRepository;
    @Mock private UsuarioRepository usuarioRepository;
    @Mock private OdontologoRepository odontologoRepository;
    @Mock private CitaRepository citaRepository;
    @Mock private PlanRepository planRepository;
    @Mock private CancelacionService cancelacionService;
    @Mock private TokenRevocationCache tokenRevocationCache;
    @Mock private PasswordEncoder passwordEncoder;

    private BajaDePaciente servicio;

    private UUID fichaId;
    private Ficha ficha;
    private Usuario titular;
    private Usuario administrador;

    @BeforeEach
    void setUp() {
        servicio = new BajaDePaciente(fichaRepository, usuarioRepository, odontologoRepository,
                citaRepository, planRepository, cancelacionService, tokenRevocationCache,
                passwordEncoder, "America/Lima");

        fichaId = UUID.randomUUID();
        ficha = Ficha.builder().id(fichaId).documento("71234567").numeroHistoria("HC-00001").build();
        titular = Usuario.builder().id(UUID.randomUUID()).rol("PACIENTE").activo(true)
                .contrasenaHash(HASH).ficha(ficha).build();
        administrador = Usuario.builder().id(UUID.randomUUID()).rol("ADMINISTRADOR").activo(true).build();

        when(fichaRepository.findParaBaja(fichaId)).thenReturn(Optional.of(ficha));
        when(usuarioRepository.findById(titular.getId())).thenReturn(Optional.of(titular));
        when(usuarioRepository.findById(administrador.getId())).thenReturn(Optional.of(administrador));
        when(usuarioRepository.findByFichaId(fichaId)).thenReturn(Optional.of(titular));
        when(passwordEncoder.matches(CLAVE, HASH)).thenReturn(true);
        when(citaRepository.findFuturasParaBaja(eq(fichaId), any())).thenReturn(List.of());
        when(planRepository.findActivosParaBaja(fichaId)).thenReturn(List.of());
    }

    @AfterEach
    void limpiar() {
        SecurityContextHolder.clearContext();
    }

    private void autenticar(Usuario usuario) {
        SecurityContextHolder.getContext().setAuthentication(new UsernamePasswordAuthenticationToken(
                usuario.getId().toString(), null,
                List.of(new SimpleGrantedAuthority("SCOPE_" + usuario.getRol()))));
    }

    private static BajaPacienteRequestDTO peticion(String contrasena) {
        return BajaPacienteRequestDTO.builder().motivo("  Me mudo de ciudad ").contrasena(contrasena).build();
    }

    // ------------------------------------------------------------------
    // Baja: efectos
    // ------------------------------------------------------------------

    @Test
    void darDeBaja_comoAdministrador_marcaLaFichaConMotivoYResponsable() {
        autenticar(administrador);

        servicio.darDeBaja(fichaId, peticion(null));

        assertTrue(ficha.estaDadaDeBaja());
        assertEquals("Me mudo de ciudad", ficha.getMotivoBaja());
        assertEquals(administrador, ficha.getBajaPor());
    }

    @Test
    void darDeBaja_cancelaLasCitasFuturasSinPasarElMotivoDelPaciente() {
        autenticar(administrador);
        Cita cita = Cita.builder().id(UUID.randomUUID()).estado(Cita.ESTADO_CONFIRMADA).build();
        when(citaRepository.findFuturasParaBaja(eq(fichaId), any())).thenReturn(List.of(cita));

        servicio.darDeBaja(fichaId, peticion(null));

        verify(cancelacionService).registrarCancelacion(cita,
                BajaDePaciente.MOTIVO_EN_CITAS_Y_PLANES, administrador);
    }

    @Test
    void darDeBaja_suspendeLosPlanesActivos() {
        autenticar(administrador);
        Plan plan = Plan.builder().id(UUID.randomUUID()).activo(true).build();
        when(planRepository.findActivosParaBaja(fichaId)).thenReturn(List.of(plan));

        servicio.darDeBaja(fichaId, peticion(null));

        assertFalse(plan.getActivo());
        assertEquals(BajaDePaciente.MOTIVO_EN_CITAS_Y_PLANES, plan.getMotivoSuspension());
    }

    @Test
    void darDeBaja_desactivaLaCuentaYRevocaSusTokens() {
        autenticar(administrador);
        OffsetDateTime antes = OffsetDateTime.now().minusDays(1);
        titular.setTokensValidosDesde(antes);

        servicio.darDeBaja(fichaId, peticion(null));

        assertFalse(titular.getActivo());
        assertTrue(titular.getTokensValidosDesde().isAfter(antes));
        verify(tokenRevocationCache).invalidarTrasCommit(titular.getId());
    }

    @Test
    void darDeBaja_deUnaFichaSinCuenta_seAplicaIgual() {
        autenticar(administrador);
        when(usuarioRepository.findByFichaId(fichaId)).thenReturn(Optional.empty());

        servicio.darDeBaja(fichaId, peticion(null));

        assertTrue(ficha.estaDadaDeBaja());
        verify(tokenRevocationCache, never()).invalidarTrasCommit(any());
    }

    @Test
    void darDeBaja_comoTitularConSuContrasena_quedaComoResponsable() {
        autenticar(titular);

        servicio.darDeBaja(fichaId, peticion(CLAVE));

        assertEquals(titular, ficha.getBajaPor());
        assertFalse(titular.getActivo());
    }

    // ------------------------------------------------------------------
    // Baja: rechazos y su orden
    // ------------------------------------------------------------------

    @Test
    void darDeBaja_comoPacienteSobreOtraFicha_lanzaForbiddenSinCargarla() {
        autenticar(titular);
        UUID otra = UUID.randomUUID();

        ResponseStatusException ex = assertThrows(ResponseStatusException.class,
                () -> servicio.darDeBaja(otra, peticion(CLAVE)));

        assertEquals(HttpStatus.FORBIDDEN, ex.getStatusCode());
        verify(fichaRepository, never()).findParaBaja(any());
    }

    @Test
    void darDeBaja_comoPacienteConContrasenaIncorrecta_lanzaIllegalArgument() {
        autenticar(titular);

        assertThrows(IllegalArgumentException.class, () -> servicio.darDeBaja(fichaId, peticion("otra")));

        assertFalse(ficha.estaDadaDeBaja());
    }

    @Test
    void darDeBaja_comoPacienteSinContrasena_lanzaIllegalArgument() {
        autenticar(titular);

        assertThrows(IllegalArgumentException.class, () -> servicio.darDeBaja(fichaId, peticion(null)));
    }

    @Test
    void darDeBaja_comoAdministradorDeUnaFichaInexistente_lanzaNotFound() {
        autenticar(administrador);

        assertThrows(ResourceNotFoundException.class,
                () -> servicio.darDeBaja(UUID.randomUUID(), peticion(null)));
    }

    @Test
    void darDeBaja_deLaFichaDeUnOdontologo_lanzaNotFound() {
        autenticar(administrador);
        when(odontologoRepository.existsByFichaId(fichaId)).thenReturn(true);

        assertThrows(ResourceNotFoundException.class, () -> servicio.darDeBaja(fichaId, peticion(null)));
    }

    @Test
    void darDeBaja_deUnaFichaConCuentaDelPersonal_lanzaIllegalState() {
        autenticar(administrador);
        titular.setRol("RECEPCIONISTA");

        assertThrows(IllegalStateException.class, () -> servicio.darDeBaja(fichaId, peticion(null)));

        assertFalse(ficha.estaDadaDeBaja());
    }

    @Test
    void darDeBaja_dosVeces_laSegundaLanzaIllegalState() {
        autenticar(administrador);
        servicio.darDeBaja(fichaId, peticion(null));

        assertThrows(IllegalStateException.class, () -> servicio.darDeBaja(fichaId, peticion(null)));
    }

    // ------------------------------------------------------------------
    // Reactivación
    // ------------------------------------------------------------------

    @Test
    void reactivar_quitaLaMarcaYDevuelveElAcceso() {
        autenticar(administrador);
        servicio.darDeBaja(fichaId, peticion(null));

        servicio.reactivar(fichaId);

        assertFalse(ficha.estaDadaDeBaja());
        assertNull(ficha.getMotivoBaja());
        assertNull(ficha.getBajaPor());
        assertTrue(titular.getActivo());
    }

    @Test
    void reactivar_unaFichaActiva_lanzaIllegalState() {
        assertThrows(IllegalStateException.class, () -> servicio.reactivar(fichaId));
    }

    @Test
    void reactivar_unaFichaInexistente_lanzaNotFound() {
        assertThrows(ResourceNotFoundException.class, () -> servicio.reactivar(UUID.randomUUID()));
    }

    // ------------------------------------------------------------------
    // Borrado físico
    // ------------------------------------------------------------------

    @Test
    void eliminar_sinHistorial_desvinculaLaCuentaBorraLaFichaYLuegoLaCuenta() {
        servicio.eliminar(fichaId);

        assertNull(titular.getFicha());
        var orden = inOrder(usuarioRepository, fichaRepository);
        orden.verify(usuarioRepository).flush();
        orden.verify(fichaRepository).delete(ficha);
        orden.verify(fichaRepository).flush();
        orden.verify(usuarioRepository).delete(titular);
    }

    @Test
    void eliminar_conCitas_lanzaIllegalStateSinBorrarNada() {
        when(citaRepository.existsByFichaId(fichaId)).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> servicio.eliminar(fichaId));

        verify(fichaRepository, never()).delete(any());
    }

    @Test
    void eliminar_conPlanes_lanzaIllegalStateSinBorrarNada() {
        when(planRepository.existsByFichaId(fichaId)).thenReturn(true);

        assertThrows(IllegalStateException.class, () -> servicio.eliminar(fichaId));

        verify(fichaRepository, never()).delete(any());
    }

    @Test
    void eliminar_siLaBaseLoRechaza_traduceElFalloAIllegalState() {
        // Entre comprobar y borrar cabe una reserva: la garantía es la clave ajena.
        doThrow(new DataIntegrityViolationException("fk_cita_ficha")).when(fichaRepository).flush();

        assertThrows(IllegalStateException.class, () -> servicio.eliminar(fichaId));
    }

    @Test
    void eliminar_conCuentaDelPersonal_lanzaIllegalState() {
        titular.setRol("ADMINISTRADOR");

        assertThrows(IllegalStateException.class, () -> servicio.eliminar(fichaId));

        verify(fichaRepository, never()).delete(any());
    }
}
