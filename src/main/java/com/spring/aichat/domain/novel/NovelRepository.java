package com.spring.aichat.domain.novel;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Lock;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface NovelRepository extends JpaRepository<Novel, Long> {

    List<Novel> findByUserIdOrderByUpdatedAtDesc(Long userId);

    long countByUserId(Long userId);

    /**
     * 한 이야기의 쓰기를 줄 세운다. ⚠ 잠금 조회는 세션에 이미 있는 낡은 객체를 새로 읽지 않는다 —
     * 반드시 <b>새 트랜잭션의 첫 조회</b>로 쓴다({@code NovelDbWorker}가 요청 스레드 밖에서 그렇게 연다).
     */
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select n from Novel n where n.id = :id")
    Optional<Novel> lockById(@Param("id") Long id);
}
