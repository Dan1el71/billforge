package com.billforge.app.security;

import jakarta.servlet.http.HttpServletRequest;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.stereotype.Component;
import org.springframework.util.StringUtils;
import org.springframework.web.context.request.RequestContextHolder;
import org.springframework.web.context.request.ServletRequestAttributes;

import java.net.InetAddress;
import java.net.UnknownHostException;
import java.util.ArrayList;
import java.util.List;

/**
 * Resolves the client address used for login rate limiting.
 *
 * <p>{@code remoteAddr} is authoritative unless the immediate peer is a
 * configured trusted proxy. In that case the first {@code X-Forwarded-For}
 * entry (or {@code X-Real-IP}) is used. This prevents a direct client from
 * choosing its own rate-limit bucket with a spoofed header, which is the
 * default deployment in docker-compose where the app is published directly.</p>
 *
 * <p>Configure trusted proxies with {@code app.http.trusted-proxies}, a
 * comma-separated list of IP addresses or CIDR blocks (IPv4 or IPv6). An empty
 * list trusts nobody.</p>
 */
@Component
@Slf4j
public class ClientIpResolver {

    private final List<IpRange> trustedProxies;

    public ClientIpResolver(@Value("${app.http.trusted-proxies:}") String trustedProxies) {
        this.trustedProxies = parseRanges(trustedProxies);
        if (this.trustedProxies.isEmpty()) {
            log.info("No trusted proxies configured: X-Forwarded-For is ignored");
        } else {
            log.info("Trusted proxies configured: {}", trustedProxies);
        }
    }

    /**
     * Resolves the client for the current servlet request, or returns null when
     * called outside a request (schedulers, async work).
     */
    public String resolveCurrentRequest() {
        if (RequestContextHolder.getRequestAttributes() instanceof ServletRequestAttributes attributes) {
            return resolve(attributes.getRequest());
        }
        return null;
    }

    public String resolve(HttpServletRequest request) {
        String remoteAddr = request.getRemoteAddr();

        if (!isTrusted(remoteAddr)) {
            return remoteAddr;
        }

        String forwarded = request.getHeader("X-Forwarded-For");
        if (StringUtils.hasText(forwarded)) {
            String first = forwarded.split(",")[0].trim();
            if (StringUtils.hasText(first)) {
                return first;
            }
        }

        String realIp = request.getHeader("X-Real-IP");
        if (StringUtils.hasText(realIp)) {
            return realIp.trim();
        }

        return remoteAddr;
    }

    private boolean isTrusted(String address) {
        if (!StringUtils.hasText(address) || trustedProxies.isEmpty()) {
            return false;
        }
        try {
            InetAddress candidate = InetAddress.getByName(address);
            return trustedProxies.stream().anyMatch(range -> range.contains(candidate));
        } catch (UnknownHostException e) {
            log.warn("Cannot parse remote address as an IP: {}", address);
            return false;
        }
    }

    private List<IpRange> parseRanges(String raw) {
        List<IpRange> ranges = new ArrayList<>();
        if (!StringUtils.hasText(raw)) {
            return ranges;
        }
        for (String value : raw.split(",")) {
            String trimmed = value.trim();
            if (trimmed.isEmpty()) {
                continue;
            }
            try {
                ranges.add(IpRange.parse(trimmed));
            } catch (IllegalArgumentException e) {
                log.warn("Ignoring invalid trusted proxy entry '{}': {}", trimmed, e.getMessage());
            }
        }
        return List.copyOf(ranges);
    }

    private record IpRange(byte[] network, int prefixLength) {

        static IpRange parse(String value) {
            String[] parts = value.split("/", 2);
            try {
                InetAddress address = InetAddress.getByName(parts[0]);
                byte[] bytes = address.getAddress();
                int prefix = parts.length == 2 ? Integer.parseInt(parts[1]) : bytes.length * 8;
                if (prefix < 0 || prefix > bytes.length * 8) {
                    throw new IllegalArgumentException("prefix out of range: " + prefix);
                }
                byte[] masked = bytes.clone();
                for (int i = 0; i < masked.length; i++) {
                    int bits = Math.max(0, Math.min(8, prefix - i * 8));
                    int mask = bits == 0 ? 0 : (0xFF << (8 - bits)) & 0xFF;
                    masked[i] = (byte) (masked[i] & mask);
                }
                return new IpRange(masked, prefix);
            } catch (UnknownHostException e) {
                throw new IllegalArgumentException("not an IP address: " + parts[0], e);
            } catch (NumberFormatException e) {
                throw new IllegalArgumentException("invalid prefix: " + value, e);
            }
        }

        boolean contains(InetAddress candidate) {
            byte[] address = candidate.getAddress();
            if (address.length != network.length) {
                return false;
            }
            for (int i = 0; i < network.length; i++) {
                int bits = Math.max(0, Math.min(8, prefixLength - i * 8));
                int mask = bits == 0 ? 0 : (0xFF << (8 - bits)) & 0xFF;
                if ((address[i] & mask) != (network[i] & mask)) {
                    return false;
                }
            }
            return true;
        }
    }
}
