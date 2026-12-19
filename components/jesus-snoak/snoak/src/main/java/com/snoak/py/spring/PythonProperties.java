package com.snoak.py.spring;

import com.snoak.py.Limits;
import com.snoak.py.ResilientPythonExecutor;
import java.time.Duration;
import org.springframework.boot.context.properties.ConfigurationProperties;

/** Configuration under {@code snoak.python.*}. */
@ConfigurationProperties("snoak.python")
public class PythonProperties {
    private long maxSteps = Limits.defaults().maxSteps();
    private int maxCallDepth = Limits.defaults().maxCallDepth();
    private long maxMillis = Limits.defaults().maxMillis();
    private long maxOutputChars = Limits.defaults().maxOutputChars();
    private int maxSourceChars = 100_000;
    private final Web web = new Web();
    private final Resilience resilience = new Resilience();
    private final Net net = new Net();
    private final Security security = new Security();
    private final Firewall firewall = new Firewall();

    public Limits toLimits() {
        return Limits.defaults().withMaxSteps(maxSteps).withMaxCallDepth(maxCallDepth)
                .withMaxMillis(maxMillis).withMaxOutputChars(maxOutputChars);
    }

    public long getMaxSteps() { return maxSteps; }
    public void setMaxSteps(long v) { this.maxSteps = v; }
    public int getMaxCallDepth() { return maxCallDepth; }
    public void setMaxCallDepth(int v) { this.maxCallDepth = v; }
    public long getMaxMillis() { return maxMillis; }
    public void setMaxMillis(long v) { this.maxMillis = v; }
    public long getMaxOutputChars() { return maxOutputChars; }
    public void setMaxOutputChars(long v) { this.maxOutputChars = v; }
    public int getMaxSourceChars() { return maxSourceChars; }
    public void setMaxSourceChars(int v) { this.maxSourceChars = v; }
    public Web getWeb() { return web; }
    public Resilience getResilience() { return resilience; }
    public Net getNet() { return net; }
    public Security getSecurity() { return security; }
    public Firewall getFirewall() { return firewall; }

    /**
     * Built-in firewall in front of the REST endpoint ({@code snoak.python.firewall.*}); on by default. It runs before
     * the body is read, so dropped traffic costs neither parsing nor interpreter time.
     */
    public static class Firewall {
        private boolean enabled = true;
        /** CIDR ranges allowed to reach the endpoint; empty means any address that is not denied. */
        private java.util.List<String> allowCidrs = new java.util.ArrayList<>();
        /** CIDR ranges that are always dropped (checked before {@link #allowCidrs}). */
        private java.util.List<String> denyCidrs = new java.util.ArrayList<>();
        /** Reverse proxies whose {@code X-Forwarded-For} is believed; empty means the header is ignored. */
        private java.util.List<String> trustedProxies = new java.util.ArrayList<>();
        /** Browser origins allowed to call the endpoint; empty means a request carrying {@code Origin} is refused. */
        private java.util.List<String> allowedOrigins = new java.util.ArrayList<>();
        /** Refuse bodies that are not {@code application/json} (415): blocks form-based cross-site posts. */
        private boolean requireJson = true;
        /** In-flight requests one client may hold at once, so a single client cannot take the whole bulkhead. */
        private int maxConcurrentPerClient = 4;
        /**
         * Accept a remote address the servlet container rewrote from forwarded headers
         * ({@code server.forward-headers-strategy=native|framework}, which Spring Boot also turns on by itself on
         * Kubernetes, Cloud Foundry, Heroku and Azure). Off by default: startup fails instead, because the container's
         * default trusted ranges let any in-cluster client pick its own address. Prefer {@link #trustedProxies}.
         */
        private boolean trustContainerForwarding = false;

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public java.util.List<String> getAllowCidrs() { return allowCidrs; }
        public void setAllowCidrs(java.util.List<String> v) { this.allowCidrs = v == null ? new java.util.ArrayList<>() : v; }
        public java.util.List<String> getDenyCidrs() { return denyCidrs; }
        public void setDenyCidrs(java.util.List<String> v) { this.denyCidrs = v == null ? new java.util.ArrayList<>() : v; }
        public java.util.List<String> getTrustedProxies() { return trustedProxies; }
        public void setTrustedProxies(java.util.List<String> v) { this.trustedProxies = v == null ? new java.util.ArrayList<>() : v; }
        public java.util.List<String> getAllowedOrigins() { return allowedOrigins; }
        public void setAllowedOrigins(java.util.List<String> v) { this.allowedOrigins = v == null ? new java.util.ArrayList<>() : v; }
        public boolean isRequireJson() { return requireJson; }
        public void setRequireJson(boolean v) { this.requireJson = v; }
        public boolean isTrustContainerForwarding() { return trustContainerForwarding; }
        public void setTrustContainerForwarding(boolean v) { this.trustContainerForwarding = v; }
        public int getMaxConcurrentPerClient() { return maxConcurrentPerClient; }
        public void setMaxConcurrentPerClient(int v) { this.maxConcurrentPerClient = Math.max(1, v); }
    }

    /** IDS/IPS/vaccine for the REST endpoint ({@code snoak.python.security.*}); on by default. */
    public static class Security {
        private boolean enabled = true;
        private boolean vaccine = true;
        private int maxRequestsPerMinute = 120;
        private int maxStrikes = 5;
        private long strikeWindowSeconds = 60;
        private long banSeconds = 300;
        private int maxTrackedClients = 10_000;
        private java.util.List<String> extraSignatures = new java.util.ArrayList<>();

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public boolean isVaccine() { return vaccine; }
        public void setVaccine(boolean v) { this.vaccine = v; }
        public int getMaxRequestsPerMinute() { return maxRequestsPerMinute; }
        public void setMaxRequestsPerMinute(int v) { this.maxRequestsPerMinute = v; }
        public int getMaxStrikes() { return maxStrikes; }
        public void setMaxStrikes(int v) { this.maxStrikes = Math.max(1, v); }
        public long getStrikeWindowSeconds() { return strikeWindowSeconds; }
        public void setStrikeWindowSeconds(long v) { this.strikeWindowSeconds = Math.max(1, v); }
        public long getBanSeconds() { return banSeconds; }
        public void setBanSeconds(long v) { this.banSeconds = Math.max(1, v); }
        public int getMaxTrackedClients() { return maxTrackedClients; }
        public void setMaxTrackedClients(int v) { this.maxTrackedClients = Math.max(1, v); }
        public java.util.List<String> getExtraSignatures() { return extraSignatures; }
        public void setExtraSignatures(java.util.List<String> v) { this.extraSignatures = v; }
    }

    /** Script networking ({@code snoak.python.net.*}); off by default. */
    public static class Net {
        private boolean enabled = false;
        private java.util.Set<String> allowedHosts = new java.util.LinkedHashSet<>();
        private boolean allowHttp = false;
        private boolean allowPrivateAddresses = false;
        private int maxRequests = 10;
        private long maxResponseBytes = 1_048_576L;
        private long timeoutMillis = 5_000L;
        private String proxyHost = "";
        private int proxyPort = 0;
        private java.util.Set<String> vpnNetworks = new java.util.LinkedHashSet<>();

        public com.snoak.py.NetPolicy toPolicy() {
            return com.snoak.py.NetPolicy.disabled().withEnabled(enabled).withAllowedHosts(allowedHosts)
                    .withAllowHttp(allowHttp).withAllowPrivateAddresses(allowPrivateAddresses)
                    .withMaxRequests(maxRequests).withMaxResponseBytes(maxResponseBytes).withTimeoutMillis(timeoutMillis)
                    .withProxy(proxyHost, proxyPort).withVpnNetworks(vpnNetworks);
        }

        public String getProxyHost() { return proxyHost; }
        public void setProxyHost(String v) { this.proxyHost = v; }
        public int getProxyPort() { return proxyPort; }
        public void setProxyPort(int v) { this.proxyPort = v; }
        public java.util.Set<String> getVpnNetworks() { return vpnNetworks; }
        public void setVpnNetworks(java.util.Set<String> v) { this.vpnNetworks = v; }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public java.util.Set<String> getAllowedHosts() { return allowedHosts; }
        public void setAllowedHosts(java.util.Set<String> v) { this.allowedHosts = v; }
        public boolean isAllowHttp() { return allowHttp; }
        public void setAllowHttp(boolean v) { this.allowHttp = v; }
        public boolean isAllowPrivateAddresses() { return allowPrivateAddresses; }
        public void setAllowPrivateAddresses(boolean v) { this.allowPrivateAddresses = v; }
        public int getMaxRequests() { return maxRequests; }
        public void setMaxRequests(int v) { this.maxRequests = v; }
        public long getMaxResponseBytes() { return maxResponseBytes; }
        public void setMaxResponseBytes(long v) { this.maxResponseBytes = v; }
        public long getTimeoutMillis() { return timeoutMillis; }
        public void setTimeoutMillis(long v) { this.timeoutMillis = v; }
    }

    public static class Web {
        /** Expose the REST endpoint. Off by default: it executes caller-supplied code, so secure it before enabling. */
        private boolean enabled = false;
        private String path = "/python/run";
        /** If set, callers must send it in the {@code X-Snoak-Key} header (constant-time compare). */
        private String apiKey = "";

        private int maxVariables = 100;
        private long maxBodyBytes = 1_048_576L;

        public long getMaxBodyBytes() { return maxBodyBytes; }
        public void setMaxBodyBytes(long v) { this.maxBodyBytes = Math.max(1, v); }

        public int getMaxVariables() { return maxVariables; }
        public void setMaxVariables(int v) { this.maxVariables = v; }
        public String getApiKey() { return apiKey; }
        public void setApiKey(String v) { this.apiKey = v; }

        public boolean isEnabled() { return enabled; }
        public void setEnabled(boolean v) { this.enabled = v; }
        public String getPath() { return path; }
        public void setPath(String v) { this.path = v; }
    }

    /** Bulkhead, circuit breaker and retry settings ({@code snoak.python.resilience.*}). */
    public static class Resilience {
        private int maxConcurrent = 16;
        private long maxWaitMillis = 200;
        private int retryAttempts = 0;
        private long retryBackoffMillis = 100;
        private float failureRateThreshold = 50f;
        private int slidingWindow = 20;
        private long openSeconds = 30;

        public ResilientPythonExecutor.Config toConfig() {
            return new ResilientPythonExecutor.Config(maxConcurrent, Duration.ofMillis(maxWaitMillis), retryAttempts,
                    Duration.ofMillis(retryBackoffMillis), failureRateThreshold, slidingWindow, Duration.ofSeconds(openSeconds));
        }

        public int getMaxConcurrent() { return maxConcurrent; }
        public void setMaxConcurrent(int v) { this.maxConcurrent = v; }
        public long getMaxWaitMillis() { return maxWaitMillis; }
        public void setMaxWaitMillis(long v) { this.maxWaitMillis = v; }
        public int getRetryAttempts() { return retryAttempts; }
        public void setRetryAttempts(int v) { this.retryAttempts = v; }
        public long getRetryBackoffMillis() { return retryBackoffMillis; }
        public void setRetryBackoffMillis(long v) { this.retryBackoffMillis = v; }
        public float getFailureRateThreshold() { return failureRateThreshold; }
        public void setFailureRateThreshold(float v) { this.failureRateThreshold = v; }
        public int getSlidingWindow() { return slidingWindow; }
        public void setSlidingWindow(int v) { this.slidingWindow = v; }
        public long getOpenSeconds() { return openSeconds; }
        public void setOpenSeconds(long v) { this.openSeconds = v; }
    }
}
