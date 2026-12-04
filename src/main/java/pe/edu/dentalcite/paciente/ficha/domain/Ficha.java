package pe.edu.dentalcite.ficha.domain;

import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.FetchType;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.PrePersist;
import jakarta.persistence.Table;
import lombok.AllArgsConstructor;
import lombok.Builder;
import lombok.Getter;
import lombok.NoArgsConstructor;
import lombok.Setter;
import pe.edu.dentalcite.usuario.domain.Usuario;

import java.time.OffsetDateTime;
import java.util.UUID;

@Entity
@Table(name = "fichas")
@Getter
@Setter
@NoArgsConstructor
@AllArgsConstructor
@Builder
public class Ficha {
    
    @Id
    @GeneratedValue(strategy = GenerationType.UUID)
    private UUID id;

    @Column(name = "tipo_documento", nullable = false, length = 20)
    @Builder.Default
    private String tipoDocumento = "DNI";

    @Column(nullable = false)
    private String documento;

    @Column(length = 100)
    private String nombres;

    @Column(length = 100)
    private String apellidos;

    private String telefono;

    @Column(name = "numero_historia", nullable = false, unique = true)
    private String numeroHistoria;

    @Column(columnDefinition = "text")
    private String alergias;

    /** Cuándo se dio de baja. Es la marca: una ficha sin fecha sigue activa. */
    @Column(name = "dado_de_baja_en")
    private OffsetDateTime dadoDeBajaEn;

    @Column(name = "motivo_baja", length = 300)
    private String motivoBaja;

    /** Quién ordenó la baja: el propio paciente o un administrador. */
    @ManyToOne(fetch = FetchType.LAZY)
    @JoinColumn(name = "baja_por_usuario_id")
    private Usuario bajaPor;

    public boolean estaDadaDeBaja() {
        return dadoDeBajaEn != null;
    }

    public void darDeBaja(String motivo, Usuario responsable, OffsetDateTime cuando) {
        this.dadoDeBajaEn = cuando;
        this.motivoBaja = motivo;
        this.bajaPor = responsable;
    }

    public void reactivar() {
        this.dadoDeBajaEn = null;
        this.motivoBaja = null;
        this.bajaPor = null;
    }

    @PrePersist
    public void aplicarTipoDocumentoPorDefecto() {
        if (tipoDocumento == null || tipoDocumento.isBlank()) {
            tipoDocumento = "DNI";
        }
    }
}
