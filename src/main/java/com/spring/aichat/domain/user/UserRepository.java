package com.spring.aichat.domain.user;

import com.spring.aichat.domain.enums.AuthProvider;
import jakarta.persistence.LockModeType;
import org.springframework.data.domain.Page;
import org.springframework.data.domain.Pageable;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Modifying;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;
import java.util.Optional;

public interface UserRepository extends JpaRepository<User, Long> {
    @Query("select u.id from User u where u.username = :username")
    Optional<Long> findIdByUsername(String username);

    boolean existsByUsername(String username);
    boolean existsByEmail(String email);
    boolean existsByCiHash(String ciHash);

    Optional<User> findByUsername(String username);

    /**
     * [D-4.5] 유저 행 비관적 쓰기 잠금 — 구독 활성화(read-then-write)의 유저 단위 직렬화용.
     * 구독 행이 없는 유저는 잠글 구독 행이 없어 레이스가 남으므로, 항상 존재하는 User 행을 잠근다.
     * 주문 단위 락(findByMerchantUidForUpdate)은 서로 다른 merchant_uid 2건을 직렬화하지 못한다.
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("SELECT u FROM User u WHERE u.id = :id")
    Optional<User> findByIdForUpdate(@Param("id") Long id);
    Optional<User> findByEmail(String email);
    Optional<User> findByProviderAndProviderId(AuthProvider provider, String providerId);

    // [Phase 6] 관리자 유저 검색 / CI 재바인딩
    Optional<User> findByCiHash(String ciHash);

    @Query("SELECT u FROM User u WHERE " +
        "LOWER(u.username) LIKE LOWER(CONCAT('%', :q, '%')) OR " +
        "LOWER(u.nickname) LIKE LOWER(CONCAT('%', :q, '%')) OR " +
        "LOWER(u.email) LIKE LOWER(CONCAT('%', :q, '%'))")
    Page<User> searchByKeyword(@Param("q") String q, Pageable pageable);

    /**
     * 비구독자 에너지 회복: +1 per 10min, max 30
     * (subscriptionTier IS NULL인 유저만 대상)
     */
    @Modifying
    @Query("UPDATE User u SET u.freeEnergy = CASE WHEN u.freeEnergy < " + EnergyRegenPolicy.FREE_MAX
        + " THEN u.freeEnergy + 1 ELSE " + EnergyRegenPolicy.FREE_MAX + " END " +
        "WHERE u.subscriptionTier IS NULL")
    int regenFreeUserEnergy();

    /**
     * 구독자 에너지 회복: +1 per 5min, max 100
     * (subscriptionTier IS NOT NULL인 유저만 대상)
     */
    @Modifying
    @Query("UPDATE User u SET u.freeEnergy = CASE WHEN u.freeEnergy < " + EnergyRegenPolicy.SUBSCRIBER_MAX
        + " THEN u.freeEnergy + 1 ELSE " + EnergyRegenPolicy.SUBSCRIBER_MAX + " END " +
        "WHERE u.subscriptionTier IS NOT NULL")
    int regenSubscriberEnergy();

    /**
     * 만료된 구독 유저의 subscriptionTier 초기화
     * (SubscriptionService.deactivateExpired()에서 호출)
     *
     * UserSubscription이 비활성화된 유저 중
     * 더 이상 활성 구독이 없는 유저의 tier를 null로.
     * freeEnergy가 30 초과하면 30으로 클램핑.
     */
    @Modifying
    @Query("UPDATE User u SET u.subscriptionTier = NULL, " +
        "u.freeEnergy = CASE WHEN u.freeEnergy > 30 THEN 30 ELSE u.freeEnergy END " +
        "WHERE u.subscriptionTier IS NOT NULL " +
        "AND u.id NOT IN (SELECT s.user.id FROM UserSubscription s WHERE s.active = true)")
    int clearExpiredSubscriptionTiers();
}
