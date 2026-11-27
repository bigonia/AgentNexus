package com.zwbd.agentnexus.sdui.resource.creation;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.SerializationFeature;
import com.zwbd.agentnexus.common.web.GlobalContext;
import com.zwbd.agentnexus.sdui.agent.AgentCanvasRenderer;
import com.zwbd.agentnexus.sdui.agent.AgentLightSequenceService;
import lombok.RequiredArgsConstructor;
import org.springframework.data.domain.PageRequest;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.time.Instant;
import java.util.HexFormat;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;

@Service
@RequiredArgsConstructor
public class CreationLibraryService {
    private final CreationRepository repository;
    private final ObjectMapper mapper;
    private final AgentCanvasRenderer canvas;
    private final AgentLightSequenceService lights;

    @Transactional
    public Map<String, Object> save(String requestId, String title, String kind, Map<String, Object> content, String derivedFrom) {
        String owner = GlobalContext.getUserId();
        String json = canonical(content);
        if (json.getBytes(StandardCharsets.UTF_8).length > 262144) throw new IllegalArgumentException("作品内容不能超过 256 KiB");
        String hash = hash(kind + "\n" + json);
        var previous = repository.findByRequestIdAndUserId(requestId, owner);
        if (previous.isPresent()) {
            var saved = previous.get();
            if (!saved.getSha256().equals(hash) || !saved.getTitle().equals(title) || !Objects.equals(saved.getDerivedFrom(), derivedFrom))
                throw new IllegalArgumentException("requestId 已用于不同作品，请使用新的 requestId");
            return view(saved, false);
        }
        switch (kind) {
            case "canvas" -> canvas.render(content, 128, 128);
            case "light_sequence" -> lights.validate(content);
            default -> throw new IllegalArgumentException("不支持的作品类型");
        }
        if (derivedFrom != null && !require(derivedFrom).getKind().equals(kind)) throw new IllegalArgumentException("派生作品类型必须相同");
        var entity = new CreationEntity();
        entity.setId(UUID.randomUUID().toString()); entity.setUserId(owner); entity.setRequestId(requestId);
        entity.setTitle(title); entity.setKind(kind); entity.setSha256(hash); entity.setDerivedFrom(derivedFrom);
        entity.setContent(copy(json)); entity.setCreatedAt(Instant.now());
        return view(repository.saveAndFlush(entity), false);
    }

    @Transactional(readOnly = true)
    public Map<String, Object> list(String kind, int page) {
        var pagination = PageRequest.of(page, 8);
        var rows = kind == null ? repository.findByUserIdOrderByCreatedAtDescIdDesc(GlobalContext.getUserId(), pagination)
                : repository.findByUserIdAndKindOrderByCreatedAtDescIdDesc(GlobalContext.getUserId(), kind, pagination);
        var result = new LinkedHashMap<String, Object>();
        result.put("ok", true); result.put("creations", rows.stream().map(e -> view(e, false)).toList());
        result.put("page", page);
        if (rows.size() == 8) result.put("nextPage", page + 1);
        return result;
    }

    @Transactional(readOnly = true)
    public CreationEntity require(String id) {
        return repository.findByIdAndUserId(id, GlobalContext.getUserId())
                .orElseThrow(() -> new IllegalArgumentException("作品不存在或不属于当前用户"));
    }

    public Map<String, Object> view(CreationEntity entity, boolean includeContent) {
        var result = new LinkedHashMap<String, Object>();
        result.put("creationId", entity.getId()); result.put("kind", entity.getKind()); result.put("title", entity.getTitle());
        result.put("sha256", entity.getSha256()); result.put("createdAt", entity.getCreatedAt().toString());
        result.put("immutable", true);
        if (entity.getDerivedFrom() != null) result.put("derivedFrom", entity.getDerivedFrom());
        if (includeContent) result.put("content", copy(canonical(entity.getContent())));
        return result;
    }

    private String canonical(Map<String, Object> content) {
        try { return mapper.writer().with(SerializationFeature.ORDER_MAP_ENTRIES_BY_KEYS).writeValueAsString(content); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("作品内容无法序列化", e); }
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> copy(String json) {
        try { return mapper.readValue(json, LinkedHashMap.class); }
        catch (JsonProcessingException e) { throw new IllegalArgumentException("作品内容无法解析", e); }
    }

    private static String hash(String source) {
        try { return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(source.getBytes(StandardCharsets.UTF_8))); }
        catch (NoSuchAlgorithmException e) { throw new IllegalStateException(e); }
    }
}
