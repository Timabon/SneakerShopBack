package com.example.sneakershop.catalog;

import jakarta.persistence.LockModeType;
import java.util.List;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.stereotype.Repository;

@Repository
public interface CatalogRepository extends JpaRepository<Catalog, Long> {

  Catalog findByCatalogName(String catalogName);

  @Lock(LockModeType.PESSIMISTIC_WRITE)
  @Query("SELECT c FROM Catalog c WHERE c.catalogId IN :ids ORDER BY c.catalogId")
  List<Catalog> lockAllByIds(List<Long> ids);
}
