package com.pulseguard.security;

import jakarta.servlet.http.HttpServletRequest;

import java.util.ArrayDeque;
import java.util.Deque;
import java.util.Locale;

/**
 * Shared path extraction and canonicalization helper for security filters.
 * Strips matrix parameters, collapses redundant slashes, and resolves dot-segments
 * so path traversal tricks cannot bypass authentication or CSP checks.
 */
final class RequestPathNormalizer {

    private RequestPathNormalizer() {
    }

    static String extractRawPath(HttpServletRequest request) {
        String uri = request.getRequestURI();
        if (uri == null || uri.isEmpty()) {
            return "/";
        }
        String contextPath = request.getContextPath();
        if (contextPath != null && !contextPath.isEmpty() && uri.startsWith(contextPath)) {
            uri = uri.substring(contextPath.length());
        }
        return uri.isEmpty() ? "/" : uri;
    }

    static boolean hasSuspiciousTraversalOrEncoding(String rawPath) {
        if (rawPath == null) {
            return false;
        }
        String lower = rawPath.toLowerCase(Locale.ROOT);
        return lower.contains("..")
                || lower.contains("%2e")
                || lower.contains("%2f")
                || lower.contains("%5c")
                || lower.contains("\\");
    }

    static String normalize(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        String replaced = rawPath.replace('\\', '/');
        String[] segments = replaced.split("/");
        Deque<String> stack = new ArrayDeque<>();
        for (String rawSegment : segments) {
            int semicolonIdx = rawSegment.indexOf(';');
            String segment = semicolonIdx >= 0 ? rawSegment.substring(0, semicolonIdx) : rawSegment;
            if (segment.isEmpty() || ".".equals(segment)) {
                continue;
            }
            if ("..".equals(segment)) {
                if (!stack.isEmpty()) {
                    stack.removeLast();
                }
                continue;
            }
            stack.addLast(segment);
        }
        if (stack.isEmpty()) {
            return "/";
        }
        StringBuilder sb = new StringBuilder();
        for (String segment : stack) {
            sb.append('/').append(segment);
        }
        return sb.toString();
    }

    static String normalizePercentDecodedSeparators(String rawPath) {
        if (rawPath == null || rawPath.isEmpty()) {
            return "/";
        }
        String decoded = rawPath
                .replaceAll("(?i)%2e", ".")
                .replaceAll("(?i)%2f", "/")
                .replaceAll("(?i)%5c", "/");
        return normalize(decoded);
    }
}
