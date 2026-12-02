package com.unis.service;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;

import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.*;

/**
 * Buffer's GraphQL API (https://developers.buffer.com), used by the social
 * drafts job to put winner posts into the Unis Music Buffer account.
 *
 * BUFFER_API_KEY: the personal key from Buffer → Settings → API (the free
 * plan has one). Without it this client reports itself as not configured and
 * the job does nothing.
 *
 * Buffer has no upload endpoint: images go in by public URL, and Buffer
 * fetches them when the post publishes, so the URL has to stay live.
 */
@Component
public class BufferClient {

    private static final Logger log = LoggerFactory.getLogger(BufferClient.class);
    private static final String ENDPOINT = "https://api.buffer.com";

    /** A connected Buffer channel: id, service ("instagram", "tiktok", "youtube"…) and its name. */
    public record Channel(String id, String service, String name) { }

    /** What createPost did: ok with the post id, or not with Buffer's message. */
    public record Result(boolean ok, String postId, String error) { }

    private final ObjectMapper json = new ObjectMapper();
    private final HttpClient http = HttpClient.newBuilder().connectTimeout(Duration.ofSeconds(10)).build();

    @Value("${BUFFER_API_KEY:}")
    private String apiKey;

    public boolean isConfigured() {
        return apiKey != null && !apiKey.isBlank();
    }

    /** Every channel in every organization the key's account belongs to. */
    public List<Channel> channels() throws Exception {
        JsonNode orgs = query("query { account { organizations { id } } }", Map.of())
                .path("account").path("organizations");
        List<Channel> out = new ArrayList<>();
        for (JsonNode org : orgs) {
            JsonNode chans = query(
                    "query($org: OrganizationId!) { channels(input: { organizationId: $org }) { id service name } }",
                    Map.of("org", org.path("id").asText())).path("channels");
            for (JsonNode c : chans) {
                out.add(new Channel(c.path("id").asText(), c.path("service").asText(""), c.path("name").asText("")));
            }
        }
        return out;
    }

    /**
     * Creates a post on one channel with these images, in order.
     * asDraft: true → it waits in Buffer as a draft for you to approve;
     *          false → it joins the channel's queue and publishes on its own.
     * metadata: the channel's own fields, e.g. {"instagram": {"type": "post", …}}.
     */
    public Result createPost(String channelId, String text, List<String> imageUrls,
                             boolean asDraft, Map<String, Object> metadata) {
        Map<String, Object> input = new LinkedHashMap<>();
        input.put("channelId", channelId);
        input.put("text", text);
        input.put("schedulingType", "automatic");
        input.put("mode", "addToQueue");
        input.put("saveToDraft", asDraft);
        List<Map<String, Object>> assets = new ArrayList<>();
        for (String url : imageUrls) assets.add(Map.of("image", Map.of("url", url)));
        input.put("assets", assets);
        if (metadata != null && !metadata.isEmpty()) input.put("metadata", metadata);
        try {
            JsonNode res = query(
                    "mutation($input: CreatePostInput!) { createPost(input: $input) { __typename " +
                    "... on PostActionSuccess { post { id } } ... on MutationError { message } } }",
                    Map.of("input", input)).path("createPost");
            if (res.has("post")) return new Result(true, res.path("post").path("id").asText(), null);
            String message = res.path("message").asText(res.path("__typename").asText("unknown error"));
            return new Result(false, null, message);
        } catch (Exception e) {
            return new Result(false, null, e.getMessage());
        }
    }

    /** Runs one GraphQL request and returns its "data", or throws with Buffer's error. */
    private JsonNode query(String query, Map<String, Object> variables) throws Exception {
        if (!isConfigured()) throw new IllegalStateException("BUFFER_API_KEY is not set");
        String body = json.writeValueAsString(Map.of("query", query, "variables", variables));
        HttpResponse<String> res = http.send(HttpRequest.newBuilder(URI.create(ENDPOINT))
                        .timeout(Duration.ofSeconds(30))
                        .header("Authorization", "Bearer " + apiKey.trim())
                        .header("Content-Type", "application/json")
                        .POST(HttpRequest.BodyPublishers.ofString(body))
                        .build(),
                HttpResponse.BodyHandlers.ofString());
        JsonNode root = json.readTree(res.body() == null || res.body().isBlank() ? "{}" : res.body());
        JsonNode errors = root.path("errors");
        if (res.statusCode() >= 400 || (errors.isArray() && errors.size() > 0)) {
            String message = errors.isArray() && errors.size() > 0
                    ? errors.get(0).path("message").asText("error")
                    : "HTTP " + res.statusCode();
            log.warn("[Buffer] action=request status=fail http={} err={}", res.statusCode(), message);
            throw new IllegalStateException("Buffer: " + message);
        }
        return root.path("data");
    }
}
