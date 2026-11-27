package com.zwbd.agentnexus.sdui.agent;

import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.util.Map;

/** Explicit deployment address; never inferred from request or forwarding headers. */
@Component
@ConfigurationProperties(prefix = "sdui.agent-access")
public class AgentAccessProperties {

    private String publicBaseUrl;

    public String getPublicBaseUrl() {
        return publicBaseUrl;
    }

    public void setPublicBaseUrl(String value) {
        URI uri = URI.create(value.trim());
        if (!"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || uri.getRawUserInfo() != null || uri.getRawQuery() != null || uri.getRawFragment() != null) {
            throw new IllegalArgumentException("sdui.agent-access.public-base-url must be an HTTPS base URL without credentials, query or fragment");
        }
        publicBaseUrl = uri.toASCIIString().replaceAll("/+$", "");
    }

    public Map<String, String> endpoints() {
        return Map.of(
                "serviceRoot", publicBaseUrl,
                "mcp", publicBaseUrl + "/api/v1/sdui/mcp/agent",
                "http", publicBaseUrl + "/api/v1/sdui/agent",
                "authoringHttp", publicBaseUrl + "/api/v1/sdui/agent-authoring",
                "deploymentHttp", publicBaseUrl + "/api/v1/sdui/agent-deployment");
    }
}
