package com.gateway.redireccionApis.ApiInventarios.historieta;

import com.gateway.jwt.security.JwtAuthorizationHelper;
import org.springframework.core.io.ByteArrayResource;
import org.springframework.http.HttpEntity;
import org.springframework.http.HttpHeaders;
import org.springframework.http.HttpMethod;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.util.LinkedMultiValueMap;
import org.springframework.util.MultiValueMap;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestMethod;
import org.springframework.web.bind.annotation.RestController;
import org.springframework.web.client.HttpClientErrorException;
import org.springframework.web.client.HttpServerErrorException;
import org.springframework.web.client.RestTemplate;

import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.Part;
import lombok.RequiredArgsConstructor;
import org.springframework.beans.factory.annotation.Value;

import java.nio.charset.StandardCharsets;

@RestController
@RequestMapping("/api/proxy/historietaApi")
@RequiredArgsConstructor
public class HistorietaHistProxyController {

    private final RestTemplate restTemplate;
    private final JwtAuthorizationHelper jwtAuthorizationHelper;

    @Value("${services.historieta.base-url}")
    private String serviceBaseUrl;

    @Value("${services.historieta.base-path}")
    private String serviceBasePath;

    @RequestMapping(value = {"", "/**"}, method = RequestMethod.GET)
    public ResponseEntity<?> proxyHistorietaPublic(HttpServletRequest request,
                                                     @RequestHeader HttpHeaders headers) {
        return handleProxy(request, headers);
    }

    @RequestMapping(value = {"", "/**"}, method = {RequestMethod.POST, RequestMethod.PUT, RequestMethod.DELETE})
    public ResponseEntity<?> proxyHistorietaSecure(HttpServletRequest request,
                                                    @RequestHeader HttpHeaders headers) {
        return handleProxy(request, headers);
    }

    private ResponseEntity<?> handleProxy(HttpServletRequest request, HttpHeaders headers) {
        String originalPath = request.getRequestURI().replace("/api/proxy/historietaApi", "");
        String queryString = request.getQueryString();

        var uriBuilder = org.springframework.web.util.UriComponentsBuilder
                .fromHttpUrl(serviceBaseUrl)
                .path(serviceBasePath)
                .path(originalPath);

        if (queryString != null) {
            uriBuilder.query(queryString);
        }

        String targetUrl = uriBuilder.build(true).toUriString();
        HttpMethod method = HttpMethod.valueOf(request.getMethod());
        System.out.println("HISTORIETA targetUrl: " + targetUrl + "  METHOD: " + method);

        // POST, PUT y DELETE requieren permiso de administrador
        if (method == HttpMethod.POST || method == HttpMethod.PUT || method == HttpMethod.DELETE) {
            ResponseEntity<?> tokenError = jwtAuthorizationHelper.validateTokenPresent(headers);
            if (tokenError != null) {
                return tokenError;
            }

            String token = jwtAuthorizationHelper.extractToken(headers);

            if (!jwtAuthorizationHelper.isAdmin(token)) {
                return ResponseEntity.status(403)
                        .contentType(MediaType.APPLICATION_JSON)
                        .body("{\"error\": \"Operación restringida a administradores\"}");
            }
        }

        HttpHeaders cleanHeaders = new HttpHeaders();
        headers.forEach((key, value) -> {
            String lower = key.toLowerCase();
            if (!lower.equals(HttpHeaders.CONTENT_LENGTH.toLowerCase())
                    && !lower.equals(HttpHeaders.CONTENT_TYPE.toLowerCase())
                    && !lower.equals(HttpHeaders.HOST.toLowerCase())) {
                cleanHeaders.put(key, value);
            }
        });

        HttpEntity<?> entity;
        String contentType = request.getContentType();
        boolean isMultipart = contentType != null && contentType.toLowerCase().startsWith("multipart/");

        try {
            if (isMultipart) {
                entity = buildMultipartEntity(request, cleanHeaders);
            } else {
                byte[] body = request.getInputStream().readAllBytes();
                if (contentType != null) {
                    cleanHeaders.set(HttpHeaders.CONTENT_TYPE, contentType);
                }
                entity = new HttpEntity<>(body, cleanHeaders);
            }
        } catch (Exception e) {
            return ResponseEntity.status(500)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\": \"No se pudo leer el body de la solicitud\", \"detalle\": \"" + e.getMessage() + "\"}");
        }

        try {
            ResponseEntity<String> response = restTemplate.exchange(targetUrl, method, entity, String.class);
            return ResponseEntity.status(response.getStatusCode())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(response.getBody());
        } catch (HttpClientErrorException | HttpServerErrorException ex) {
            return ResponseEntity.status(ex.getStatusCode())
                    .contentType(MediaType.APPLICATION_JSON)
                    .body(ex.getResponseBodyAsString());
        } catch (Exception ex) {
            return ResponseEntity.status(500)
                    .contentType(MediaType.APPLICATION_JSON)
                    .body("{\"error\": \"Error inesperado en el API Gateway\", \"detalle\": \"" + ex.getMessage() + "\"}");
        }
    }

    private HttpEntity<MultiValueMap<String, Object>> buildMultipartEntity(HttpServletRequest request, HttpHeaders cleanHeaders) throws Exception {
        MultiValueMap<String, Object> body = new LinkedMultiValueMap<>();

        for (Part part : request.getParts()) {
            String partName = part.getName();
            byte[] bytes = part.getInputStream().readAllBytes();
            String filename = part.getSubmittedFileName();

            HttpHeaders partHeaders = new HttpHeaders();
            String partContentType = part.getContentType();
            if (partContentType != null && !partContentType.isBlank()) {
                partHeaders.set(HttpHeaders.CONTENT_TYPE, partContentType);
            }

            if (filename != null && !filename.isBlank()) {
                ByteArrayResource resource = new ByteArrayResource(bytes) {
                    @Override
                    public String getFilename() {
                        return filename;
                    }
                };
                body.add(partName, new HttpEntity<>(resource, partHeaders));
            } else if ("datos".equals(partName)) {
                // Asegura que la parte "datos" llegue como JSON, como espera @RequestPart("datos")
                if (partContentType == null || partContentType.isBlank()) {
                    partHeaders.setContentType(MediaType.APPLICATION_JSON);
                }
                String json = new String(bytes, StandardCharsets.UTF_8);
                body.add(partName, new HttpEntity<>(json, partHeaders));
            } else {
                if (partContentType == null || partContentType.isBlank()) {
                    partHeaders.setContentType(MediaType.TEXT_PLAIN);
                }
                String value = new String(bytes, StandardCharsets.UTF_8);
                body.add(partName, new HttpEntity<>(value, partHeaders));
            }
        }

        cleanHeaders.setContentType(MediaType.MULTIPART_FORM_DATA);
        return new HttpEntity<>(body, cleanHeaders);
    }
}
