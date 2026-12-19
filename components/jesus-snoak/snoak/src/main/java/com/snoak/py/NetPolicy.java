package com.snoak.py;

import java.util.Set;

/**
 * Opt-in networking for scripts. Disabled by default; when enabled scripts get a {@code net} object with
 * in-process channels and, for allow-listed hosts only, HTTP requests.
 *
 * <p>VPN support is deliberately external: Snoak never creates tunnels. Instead it can route requests through
 * an HTTP proxy (for example a VPN gateway) and can permit private addresses inside given VPN subnets.
 *
 * @param enabled               expose {@code net} to scripts
 * @param allowedHosts          exact hosts or {@code *.suffix} patterns reachable over HTTP (empty = no HTTP)
 * @param allowHttp             permit plain http:// in addition to https://
 * @param allowPrivateAddresses permit hosts resolving to loopback/private/link-local addresses
 * @param maxRequests           HTTP requests per script run
 * @param maxResponseBytes      response body cap
 * @param timeoutMillis         per-request timeout (also bounded by the run's remaining time)
 * @param maxChannels           channels per script run
 * @param maxChannelSize        queued items per channel
 * @param proxyHost             HTTP proxy / VPN gateway all requests must go through ("" = direct)
 * @param proxyPort             proxy port (required when proxyHost is set)
 * @param vpnNetworks           CIDR ranges (e.g. {@code 10.8.0.0/24}) whose private addresses are allowed even
 *                              though {@code allowPrivateAddresses} is false
 */
public record NetPolicy(boolean enabled, Set<String> allowedHosts, boolean allowHttp, boolean allowPrivateAddresses,
                        int maxRequests, long maxResponseBytes, long timeoutMillis, int maxChannels, int maxChannelSize,
                        String proxyHost, int proxyPort, Set<String> vpnNetworks) {
    public NetPolicy {
        if (maxRequests < 0) throw new IllegalArgumentException("maxRequests must not be negative");
        if (maxResponseBytes < 1 || maxResponseBytes > Integer.MAX_VALUE) {
            throw new IllegalArgumentException("maxResponseBytes must be between 1 and " + Integer.MAX_VALUE);
        }
        if (timeoutMillis < 1) throw new IllegalArgumentException("timeoutMillis must be positive");
        if (maxChannels < 0) throw new IllegalArgumentException("maxChannels must not be negative");
        if (maxChannelSize < 0) throw new IllegalArgumentException("maxChannelSize must not be negative");
        allowedHosts = Set.copyOf(allowedHosts);
        proxyHost = proxyHost == null ? "" : proxyHost.trim();
        vpnNetworks = Set.copyOf(vpnNetworks);
        if (!proxyHost.isEmpty() && (proxyPort < 1 || proxyPort > 65535)) {
            throw new IllegalArgumentException("proxyPort must be 1-65535 when proxyHost is set");
        }
        for (String c : vpnNetworks) Cidr.parse(c);
    }

    public static NetPolicy disabled() {
        return new NetPolicy(false, Set.of(), false, false, 10, 1_048_576L, 5_000L, 64, 10_000, "", 0, Set.of());
    }

    /** Channels only; no network I/O. */
    public static NetPolicy channelsOnly() { return disabled().withEnabled(true); }

    /** Channels plus HTTPS to the given hosts. */
    public static NetPolicy allow(String... hosts) { return channelsOnly().withAllowedHosts(Set.of(hosts)); }

    public boolean hasProxy() { return !proxyHost.isEmpty(); }

    /** True when the address lies inside one of the configured VPN subnets. */
    boolean inVpn(java.net.InetAddress ip) {
        for (String c : vpnNetworks) if (Cidr.parse(c).contains(ip)) return true;
        return false;
    }

    public NetPolicy withEnabled(boolean v) {
        return new NetPolicy(v, allowedHosts, allowHttp, allowPrivateAddresses, maxRequests, maxResponseBytes, timeoutMillis, maxChannels, maxChannelSize, proxyHost, proxyPort, vpnNetworks);
    }

    public NetPolicy withAllowedHosts(Set<String> v) {
        return new NetPolicy(enabled, v, allowHttp, allowPrivateAddresses, maxRequests, maxResponseBytes, timeoutMillis, maxChannels, maxChannelSize, proxyHost, proxyPort, vpnNetworks);
    }

    public NetPolicy withAllowHttp(boolean v) {
        return new NetPolicy(enabled, allowedHosts, v, allowPrivateAddresses, maxRequests, maxResponseBytes, timeoutMillis, maxChannels, maxChannelSize, proxyHost, proxyPort, vpnNetworks);
    }

    public NetPolicy withAllowPrivateAddresses(boolean v) {
        return new NetPolicy(enabled, allowedHosts, allowHttp, v, maxRequests, maxResponseBytes, timeoutMillis, maxChannels, maxChannelSize, proxyHost, proxyPort, vpnNetworks);
    }

    public NetPolicy withMaxRequests(int v) {
        return new NetPolicy(enabled, allowedHosts, allowHttp, allowPrivateAddresses, v, maxResponseBytes, timeoutMillis, maxChannels, maxChannelSize, proxyHost, proxyPort, vpnNetworks);
    }

    public NetPolicy withMaxResponseBytes(long v) {
        return new NetPolicy(enabled, allowedHosts, allowHttp, allowPrivateAddresses, maxRequests, v, timeoutMillis, maxChannels, maxChannelSize, proxyHost, proxyPort, vpnNetworks);
    }

    public NetPolicy withTimeoutMillis(long v) {
        return new NetPolicy(enabled, allowedHosts, allowHttp, allowPrivateAddresses, maxRequests, maxResponseBytes, v, maxChannels, maxChannelSize, proxyHost, proxyPort, vpnNetworks);
    }

    /** Routes every request through the given HTTP proxy (e.g. a VPN gateway); there is no direct fallback. */
    public NetPolicy withProxy(String host, int port) {
        return new NetPolicy(enabled, allowedHosts, allowHttp, allowPrivateAddresses, maxRequests, maxResponseBytes, timeoutMillis, maxChannels, maxChannelSize, host, port, vpnNetworks);
    }

    /** Permits private addresses inside the given CIDR ranges (the VPN subnets); other private ranges stay blocked. */
    public NetPolicy withVpnNetworks(Set<String> cidrs) {
        return new NetPolicy(enabled, allowedHosts, allowHttp, allowPrivateAddresses, maxRequests, maxResponseBytes, timeoutMillis, maxChannels, maxChannelSize, proxyHost, proxyPort, cidrs);
    }

    /** Minimal IPv4/IPv6 CIDR matcher (also used by the REST firewall). Never performs a DNS lookup. */
    public record Cidr(byte[] prefix, int bits) {
        public static Cidr parse(String text) {
            String[] parts = text.trim().split("/", -1);
            if (parts.length != 2 || !isIpLiteral(parts[0])) throw new IllegalArgumentException("invalid CIDR: " + text);
            try {
                byte[] b = java.net.InetAddress.getByName(parts[0]).getAddress();
                int bits = Integer.parseInt(parts[1]);
                if (bits < 0 || bits > b.length * 8) throw new IllegalArgumentException("invalid CIDR: " + text);
                return new Cidr(b, bits);
            } catch (java.net.UnknownHostException | NumberFormatException e) {
                throw new IllegalArgumentException("invalid CIDR: " + text);
            }
        }

        /**
         * True for a dotted-quad IPv4 or an IPv6 literal. {@code InetAddress.getByName} only skips DNS for literals, so
         * anything else (for example {@code cafe}, which is all hex digits) must be refused before it gets there.
         */
        public static boolean isIpLiteral(String s) {
            if (s == null || s.isEmpty() || s.length() > 45) return false;
            if (s.indexOf(':') >= 0) return s.matches("[0-9a-fA-F:.]+");
            // Octets 0-255 without leading zeros: an out-of-range or octal-looking "address" is not passed on at all.
            return s.matches("(?:(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)\\.){3}(?:25[0-5]|2[0-4]\\d|1\\d\\d|[1-9]?\\d)");
        }

        public boolean contains(java.net.InetAddress ip) {
            byte[] b = ip.getAddress();
            if (b.length != prefix.length) return false;
            int full = bits / 8;
            for (int i = 0; i < full; i++) if (b[i] != prefix[i]) return false;
            int rem = bits % 8;
            if (rem == 0) return true;
            int mask = (0xff << (8 - rem)) & 0xff;
            return (b[full] & mask) == (prefix[full] & mask);
        }
    }
}
