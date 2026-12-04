package pe.edu.dentalcite.ficha.repository;

import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import pe.edu.dentalcite.ficha.domain.Ficha;

import java.util.Optional;
import java.util.UUID;

public interface FichaRepository extends JpaRepository<Ficha, UUID> {
    
    Optional<Ficha> findByTipoDocumentoAndDocumento(String tipoDocumento, String documento);
    boolean existsByTipoDocumentoAndDocumento(String tipoDocumento, String documento);

    @Query(value = "SELECT nextval('sq_historia_clinica')", nativeQuery = true)
    Long getNextHistoriaClinica();

    @Query("""
            SELECT f FROM Ficha f
            WHERE (:termino IS NULL
                   OR LOWER(f.apellidos) LIKE :prefijo
                   OR f.documento = :termino
                   OR UPPER(f.numeroHistoria) = UPPER(:termino))
              AND NOT EXISTS (SELECT 1 FROM Odontologo o WHERE o.ficha = f)
              AND (:incluirBajas = TRUE OR f.dadoDeBajaEn IS NULL)
            """)
    Page<Ficha> buscar(@Param("termino") String termino, @Param("prefijo") String prefijo,
            @Param("incluirBajas") boolean incluirBajas, Pageable pageable);

    /**
     * La ficha bloqueada mientras dura su baja, reactivación o borrado: sin el
     * bloqueo, dos bajas simultáneas se pisarían la fecha, el motivo y el responsable.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT f FROM Ficha f WHERE f.id = :id")
    Optional<Ficha> findParaBaja(@Param("id") UUID id);

    boolean existsByIdAndDadoDeBajaEnIsNotNull(UUID id);
}
