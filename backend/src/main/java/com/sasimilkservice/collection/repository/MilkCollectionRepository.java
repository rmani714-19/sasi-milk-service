package com.sasimilkservice.collection.repository;

import com.sasimilkservice.collection.domain.MilkCollection;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.time.LocalDate;
import java.util.List;
import java.util.Optional;
import java.util.UUID;

public interface MilkCollectionRepository extends JpaRepository<MilkCollection, Long> {

    /** date, regionId, shift, litres, count — for a route's litres statement. */
    @Query("""
            select c.collectionDate, c.regionId, c.shift, sum(c.milkQuantityLitres), count(c)
            from MilkCollection c
            where c.regionId in :regionIds and c.collectionDate between :from and :to
              and c.status in (com.sasimilkservice.collection.domain.MilkCollection.Status.CONFIRMED,
                               com.sasimilkservice.collection.domain.MilkCollection.Status.PENDING_QUALITY)
            group by c.collectionDate, c.regionId, c.shift
            order by c.collectionDate, c.regionId, c.shift
            """)
    List<Object[]> routeLitres(@Param("regionIds") java.util.Collection<Long> regionIds,
                               @Param("from") LocalDate from, @Param("to") LocalDate to);

    Optional<MilkCollection> findByClientTransactionId(UUID clientTransactionId);

    /** The not-yet-settled pours of one producer in one shift, oldest first. */
    List<MilkCollection> findByProducerIdAndCollectionDateAndShiftAndStatusAndSettlementItemIdIsNullOrderById(
            Long producerId, LocalDate collectionDate, String shift, MilkCollection.Status status);

    Optional<MilkCollection> findByPublicId(UUID publicId);

    // casts type the parameters so PostgreSQL can evaluate the `:x is null` checks
    @Query("""
            select c from MilkCollection c
            where (cast(:producerId as long) is null or c.producerId = :producerId)
              and (cast(:date as date) is null or c.collectionDate = :date)
              and (cast(:shift as string) is null or c.shift = :shift)
              and (cast(:status as string) is null or c.status = :status)
            order by c.collectionDate desc, c.id desc
            """)
    Page<MilkCollection> search(@Param("producerId") Long producerId,
                                @Param("date") LocalDate date,
                                @Param("shift") String shift,
                                @Param("status") MilkCollection.Status status,
                                Pageable pageable);

    // Owner-facing browse: date range, producer set, shift, status; ordering comes from the Pageable's Sort.
    @Query("""
            select c from MilkCollection c
            where (cast(:from as date) is null or c.collectionDate >= :from)
              and (cast(:to as date) is null or c.collectionDate <= :to)
              and (cast(:shift as string) is null or c.shift = :shift)
              and (cast(:status as string) is null or c.status = :status)
              and (:filterProducers = false or c.producerId in :producerIds)
            """)
    Page<MilkCollection> browse(@Param("from") LocalDate from,
                                @Param("to") LocalDate to,
                                @Param("shift") String shift,
                                @Param("status") MilkCollection.Status status,
                                @Param("filterProducers") boolean filterProducers,
                                @Param("producerIds") List<Long> producerIds,
                                Pageable pageable);

    @Query(value = "select nextval('collection_number_seq')", nativeQuery = true)
    long nextCollectionNumberValue();

    List<MilkCollection> findByStatusAndSettlementItemIdIsNullAndCollectionDateBetween(
            MilkCollection.Status status, LocalDate start, LocalDate end);

    long countByStatusAndCollectionDateBetweenAndRegionId(MilkCollection.Status status, LocalDate start, LocalDate end, Long regionId);

    long countByStatusAndCollectionDateBetween(MilkCollection.Status status, LocalDate start, LocalDate end);

    List<MilkCollection> findBySettlementItemId(Long settlementItemId);
}
