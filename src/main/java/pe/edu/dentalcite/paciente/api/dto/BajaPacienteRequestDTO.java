package pe.edu.dentalcite.paciente.api.dto;

import jakarta.validation.constraints.NotBlank;
import jakarta.validation.constraints.Size;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Data;
import lombok.NoArgsConstructor;

@Data
@Builder
@NoArgsConstructor
@AllArgsConstructor
public class BajaPacienteRequestDTO {

    @NotBlank(message = "Indique el motivo de la baja")
    @Size(max = 300, message = "El motivo no puede superar los 300 caracteres")
    private String motivo;

    /**
     * Obligatoria solo para el paciente: una sesión olvidada abierta no debe bastar para
     * cancelar sus citas y dejarle sin cuenta. Lo comprueba el servicio porque depende de
     * quién pide, que esta validación no conoce.
     */
    private String contrasena;
}
