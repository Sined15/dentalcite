package pe.edu.dentalcite.paciente.service;

import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.http.HttpStatus;
import org.springframework.security.core.Authentication;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.web.server.ResponseStatusException;
import pe.edu.dentalcite.auth.service.TokenRevocationCache;
import pe.edu.dentalcite.cita.repository.CitaRepository;
import pe.edu.dentalcite.cita.service.CancelacionService;
import pe.edu.dentalcite.common.exception.ResourceNotFoundException;
import pe.edu.dentalcite.ficha.domain.Ficha;
import pe.edu.dentalcite.ficha.repository.FichaRepository;
import pe.edu.dentalcite.odontologo.repository.OdontologoRepository;
import pe.edu.dentalcite.paciente.api.dto.BajaPacienteRequestDTO;
import pe.edu.dentalcite.plan.repository.PlanRepository;
import pe.edu.dentalcite.usuario.domain.Usuario;
import pe.edu.dentalcite.usuario.repository.UsuarioRepository;

import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.util.Optional;
import java.util.UUID;

/**
 * Retirar a un paciente de la clínica.
 *
 * <p>La regla general es la baja lógica: sus citas y planes son historia clínica, y las
 * claves ajenas RESTRICT ya impiden borrar la ficha que los tiene. El borrado físico
 * queda para la ficha sin historial, que es el arreglo de un alta equivocada: el
 * documento no se puede editar, así que un número mal escrito no tiene otra salida.
 *
 * <p>Es una clase aparte de {@code PacienteService} porque toca citas, planes y cuentas,
 * y todo eso tiene que caer en una sola transacción.
 */
@Slf4j
@Service
public class BajaDePaciente {

    private static final String ROL_PACIENTE = "PACIENTE";
    private static final String SCOPE_PACIENTE = "SCOPE_PACIENTE";

    /** El mismo cuerpo para lo ajeno y lo inexistente: distinguirlos revelaría qué fichas existen. */
    private static final String AJENA = "No puede dar de baja esta ficha.";

    /**
     * Lo que queda escrito en citas y planes. No es el motivo que da el paciente: ese es
     * un dato suyo, y citas y planes los lee también el odontólogo.
     */
    static final String MOTIVO_EN_CITAS_Y_PLANES = "Baja del paciente";

    private final FichaRepository fichaRepository;
    private final UsuarioRepository usuarioRepository;
    private final OdontologoRepository odontologoRepository;
    private final CitaRepository citaRepository;
    private final PlanRepository planRepository;
    private final CancelacionService cancelacionService;
    private final TokenRevocationCache tokenRevocationCache;
    private final PasswordEncoder passwordEncoder;
    private final ZoneId zona;

    public BajaDePaciente(FichaRepository fichaRepository, UsuarioRepository usuarioRepository,
            OdontologoRepository odontologoRepository, CitaRepository citaRepository,
            PlanRepository planRepository, CancelacionService cancelacionService,
            TokenRevocationCache tokenRevocationCache, PasswordEncoder passwordEncoder,
            @Value("${app.zona-horaria:America/Lima}") String zonaHoraria) {
        this.fichaRepository = fichaRepository;
        this.usuarioRepository = usuarioRepository;
        this.odontologoRepository = odontologoRepository;
        this.citaRepository = citaRepository;
        this.planRepository = planRepository;
        this.cancelacionService = cancelacionService;
        this.tokenRevocationCache = tokenRevocationCache;
        this.passwordEncoder = passwordEncoder;
        this.zona = ZoneId.of(zonaHoraria);
    }

    @Transactional
    public void darDeBaja(UUID fichaId, BajaPacienteRequestDTO peticion) {
        Usuario quienPide = usuarioAutenticado();
        if (esPaciente()) {
            verificarTitular(fichaId, quienPide, peticion.getContrasena());
        }

        Ficha ficha = cargar(fichaId);
        Optional<Usuario> cuenta = cuentaDePaciente(fichaId);
        if (ficha.estaDadaDeBaja()) {
            throw new IllegalStateException("El paciente ya está dado de baja.");
        }

        OffsetDateTime ahora = OffsetDateTime.now(zona);
        ficha.darDeBaja(peticion.getMotivo().trim(), quienPide, ahora);

        citaRepository.findFuturasParaBaja(fichaId, ahora).forEach(cita ->
                cancelacionService.registrarCancelacion(cita, MOTIVO_EN_CITAS_Y_PLANES, quienPide));
        planRepository.findActivosParaBaja(fichaId).forEach(plan ->
                plan.suspender(MOTIVO_EN_CITAS_Y_PLANES));

        cuenta.ifPresent(usuario -> {
            usuario.setActivo(false);
            usuario.revocarTokensVigentes();
            tokenRevocationCache.invalidarTrasCommit(usuario.getId());
        });

        log.info("Ficha {} dada de baja", fichaId);
    }

    /** Devuelve el acceso, pero no las citas ni los planes: esas franjas ya pueden ser de otro. */
    @Transactional
    public void reactivar(UUID fichaId) {
        Ficha ficha = cargar(fichaId);
        Optional<Usuario> cuenta = cuentaDePaciente(fichaId);
        if (!ficha.estaDadaDeBaja()) {
            throw new IllegalStateException("El paciente no está dado de baja.");
        }

        ficha.reactivar();
        cuenta.ifPresent(usuario -> usuario.setActivo(true));

        log.info("Ficha {} reactivada", fichaId);
    }

    /**
     * Las comprobaciones dan el mensaje, pero la garantía son las claves RESTRICT: entre
     * mirar y borrar cabe una reserva, y por eso el fallo de integridad se traduce igual.
     *
     * <p>El orden de los borrados importa. La cuenta se desvincula primero porque
     * {@code usuarios.ficha_id} no puede apuntar a una ficha borrada, y se borra al final
     * porque la propia ficha puede nombrarla como responsable de su baja.
     */
    @Transactional
    public void eliminar(UUID fichaId) {
        Ficha ficha = cargar(fichaId);
        Optional<Usuario> cuenta = cuentaDePaciente(fichaId);
        if (citaRepository.existsByFichaId(fichaId) || planRepository.existsByFichaId(fichaId)) {
            throw new IllegalStateException(sinBorrado());
        }

        try {
            cuenta.ifPresent(usuario -> usuario.setFicha(null));
            usuarioRepository.flush();
            fichaRepository.delete(ficha);
            fichaRepository.flush();
            cuenta.ifPresent(usuarioRepository::delete);
            usuarioRepository.flush();
        } catch (DataIntegrityViolationException e) {
            throw new IllegalStateException(sinBorrado());
        }

        log.info("Ficha {} eliminada", fichaId);
    }

    private static String sinBorrado() {
        return "El paciente tiene citas o planes y no se puede eliminar: dele de baja en su lugar.";
    }

    private void verificarTitular(UUID fichaId, Usuario quienPide, String contrasena) {
        if (quienPide.getFicha() == null || !quienPide.getFicha().getId().equals(fichaId)) {
            throw new ResponseStatusException(HttpStatus.FORBIDDEN, AJENA);
        }
        // 400 y no 401: el token es válido, y el cliente cierra la sesión ante un 401.
        if (contrasena == null || !passwordEncoder.matches(contrasena, quienPide.getContrasenaHash())) {
            throw new IllegalArgumentException("La contraseña es incorrecta.");
        }
    }

    /** La ficha de un odontólogo no es un paciente, igual que al leerla: 404. */
    private Ficha cargar(UUID fichaId) {
        Ficha ficha = fichaRepository.findParaBaja(fichaId)
                .orElseThrow(() -> new ResourceNotFoundException("Paciente no encontrado con ID: " + fichaId));
        if (odontologoRepository.existsByFichaId(fichaId)) {
            throw new ResourceNotFoundException("Paciente no encontrado con ID: " + fichaId);
        }
        return ficha;
    }

    /** Una ficha también puede ser de alguien del personal, y esa cuenta no se toca desde aquí. */
    private Optional<Usuario> cuentaDePaciente(UUID fichaId) {
        Optional<Usuario> cuenta = usuarioRepository.findByFichaId(fichaId);
        if (cuenta.isPresent() && !ROL_PACIENTE.equals(cuenta.get().getRol())) {
            throw new IllegalStateException(
                    "Esta ficha pertenece a una cuenta del personal: gestiónela desde «Cuentas de acceso».");
        }
        return cuenta;
    }

    private static boolean esPaciente() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        return auth != null && auth.getAuthorities().stream()
                .anyMatch(a -> SCOPE_PACIENTE.equals(a.getAuthority()));
    }

    private Usuario usuarioAutenticado() {
        Authentication auth = SecurityContextHolder.getContext().getAuthentication();
        if (auth == null || !auth.isAuthenticated()) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "No autenticado");
        }
        UUID usuarioId;
        try {
            usuarioId = UUID.fromString(auth.getName());
        } catch (IllegalArgumentException e) {
            throw new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuario no encontrado");
        }
        return usuarioRepository.findById(usuarioId)
                .orElseThrow(() -> new ResponseStatusException(HttpStatus.UNAUTHORIZED, "Usuario no encontrado"));
    }
}
