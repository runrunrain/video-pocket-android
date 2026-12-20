package com.dot.videopocket;

import java.net.URI;
import java.util.Locale;
import java.util.List;
import java.util.Arrays;

final class Policy {
    private static final List<String> AD_HOSTS = Arrays.asList(
        "doubleclick.net", "googlesyndication.com", "googleadservices.com",
        "exoclick.com", "trafficjunky.net", "trafficjunky.com", "juicyads.com",
        "popads.net", "adsterra.com", "taboola.com", "outbrain.com"
    );
    static URI https(String value) {
        if (value == null || value.length() > 8192) return null;
        try {
            URI u = new URI(value.trim());
            if (!"https".equalsIgnoreCase(u.getScheme()) || u.getHost() == null ||
                u.getUserInfo() != null || (u.getPort() != -1 && u.getPort() != 443)) return null;
            String host = u.getHost().toLowerCase(Locale.ROOT);
            if (!host.matches("[a-z0-9](?:[a-z0-9.-]*[a-z0-9])?") || !host.contains(".") ||
                host.contains("..") || host.matches("[0-9.]+")) return null;
            return u;
        } catch (IllegalArgumentException | java.net.URISyntaxException ex) {
            return null;
        }
    }
    static boolean within(String host, String domain) {
        if (host == null || domain == null) return false;
        String h = host.toLowerCase(Locale.ROOT), d = domain.toLowerCase(Locale.ROOT);
        return h.equals(d) || h.endsWith("." + d);
    }
    static String siteScope(URI u) {
        String h = u.getHost().toLowerCase(Locale.ROOT);
        return h.startsWith("www.") ? h.substring(4) : h;
    }
    static boolean isAd(String host) {
        for (String d : AD_HOSTS) if (within(host, d)) return true;
        return false;
    }
    static boolean isDirectVideo(URI u, String mime) {
        if (u == null || isAd(u.getHost())) return false;
        String p = u.getPath();
        if (p == null) return false;
        String path = p.toLowerCase(Locale.ROOT);
        String kind = mime == null ? "" : mime.split(";", 2)[0].trim().toLowerCase(Locale.ROOT);
        return path.endsWith(".mp4") || path.endsWith(".webm") ||
            ("video/mp4".equals(kind) || "video/webm".equals(kind));
    }
    static String safeName(URI u, String mime) {
        String path = u.getPath();
        String f = path.substring(path.lastIndexOf('/') + 1).replaceAll("[^A-Za-z0-9._-]", "_");
        String lower = f.toLowerCase(Locale.ROOT);
        String extension = lower.endsWith(".webm") || (mime != null && mime.startsWith("video/webm")) ? ".webm" : ".mp4";
        if (lower.endsWith(".webm") || lower.endsWith(".mp4")) f = f.substring(0, f.lastIndexOf('.'));
        f = f.replaceFirst("^\\.+", "");
        if (f.trim().isEmpty()) f = "video";
        return f.substring(0, Math.min(f.length(), 52)) + extension;
    }
}
