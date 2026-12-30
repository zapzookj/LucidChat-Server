package com.spring.aichat.domain.novel;

import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface NovelSceneRepository extends JpaRepository<NovelScene, Long> {

    List<NovelScene> findByNovelIdOrderByIdAsc(Long novelId);
}
