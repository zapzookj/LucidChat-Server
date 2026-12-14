package com.spring.aichat.domain.llmroute;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;
import java.util.Optional;

public interface LlmRouteVersionRepository extends JpaRepository<LlmRouteVersion, Long> {
    Optional<LlmRouteVersion> findTopByOrderByVersionNoDesc();
    List<LlmRouteVersion> findTop50ByOrderByVersionNoDesc();
}
