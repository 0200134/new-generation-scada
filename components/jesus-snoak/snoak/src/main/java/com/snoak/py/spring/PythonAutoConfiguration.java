package com.snoak.py.spring;

import com.snoak.py.PyException;
import com.snoak.py.PythonEngine;
import com.snoak.py.ResilientPythonExecutor;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import org.springframework.aop.support.AopUtils;
import org.springframework.beans.factory.SmartInitializingSingleton;
import org.springframework.boot.autoconfigure.AutoConfiguration;
import org.springframework.boot.autoconfigure.condition.ConditionalOnMissingBean;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.boot.autoconfigure.condition.ConditionalOnWebApplication;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.context.ApplicationContext;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.core.annotation.AnnotatedElementUtils;
import org.springframework.util.ReflectionUtils;

/** Auto-configures a {@link PythonEngine} and binds {@link PythonFunction} bean methods into it. */
@AutoConfiguration
@EnableConfigurationProperties(PythonProperties.class)
public class PythonAutoConfiguration {

    @Bean
    @ConditionalOnMissingBean
    public PythonEngine pythonEngine(PythonProperties props) {
        return new PythonEngine(props.toLimits()).withNet(props.getNet().toPolicy());
    }

    @Bean
    @ConditionalOnMissingBean
    public ResilientPythonExecutor resilientPythonExecutor(PythonEngine engine, PythonProperties props) {
        return new ResilientPythonExecutor(engine, props.getResilience().toConfig());
    }

    @Bean
    static SmartInitializingSingleton pythonFunctionRegistrar(ApplicationContext ctx, PythonEngine engine) {
        return () -> {
            for (String beanName : ctx.getBeanDefinitionNames()) {
                Class<?> type = ctx.getType(beanName);
                if (type == null || type.getName().startsWith("org.springframework.") || !ctx.isSingleton(beanName)) continue;
                Class<?> target = AopUtils.getTargetClass(ctx.getBean(beanName));
                ReflectionUtils.doWithMethods(target, m -> register(ctx, beanName, engine, m),
                        m -> AnnotatedElementUtils.hasAnnotation(m, PythonFunction.class));
            }
        };
    }

    private static void register(ApplicationContext ctx, String beanName, PythonEngine engine, Method m) {
        PythonFunction ann = AnnotatedElementUtils.findMergedAnnotation(m, PythonFunction.class);
        if (ann == null) return;
        String name = ann.value().isEmpty() ? m.getName() : ann.value();
        ReflectionUtils.makeAccessible(m);
        engine.register(name, args -> {
            if (args.length != m.getParameterCount()) {
                throw new PyException("TypeError", name + "() takes " + m.getParameterCount() + " arguments but " + args.length + " were given");
            }
            try {
                return m.invoke(ctx.getBean(beanName), coerce(name, m, args));
            } catch (InvocationTargetException e) {
                throw PyException.host("HostError", name + "() failed", e.getTargetException());
            } catch (IllegalArgumentException | IllegalAccessException e) {
                // The reflection message is host text; the script only learns that its arguments did not fit.
                throw new PyException("TypeError", name + "(): arguments do not match the host function's parameter types");
            }
        });
    }

    // Scripts only produce Long/Double; narrow them when the Java signature asks for int/float.
    private static Object[] coerce(String name, Method m, Object[] args) {
        Class<?>[] types = m.getParameterTypes();
        Object[] out = args.clone();
        for (int i = 0; i < out.length; i++) {
            if (out[i] instanceof Long l) {
                if (types[i] == int.class || types[i] == Integer.class) {
                    // A script-supplied value that does not fit is the script's error, not a host failure.
                    if (l < Integer.MIN_VALUE || l > Integer.MAX_VALUE) throw new PyException("OverflowError", name + "() argument " + (i + 1) + " does not fit in a 32-bit int");
                    out[i] = l.intValue();
                } else if (types[i] == double.class || types[i] == Double.class) out[i] = l.doubleValue();
            }
        }
        return out;
    }

    @Configuration(proxyBeanMethods = false)
    @ConditionalOnWebApplication(type = ConditionalOnWebApplication.Type.SERVLET)
    @ConditionalOnProperty(prefix = "snoak.python.web", name = "enabled", havingValue = "true")
    static class WebConfiguration {
        @Bean
        @ConditionalOnMissingBean
        SecurityGuard securityGuard(PythonProperties props) {
            return new SecurityGuard(props.getSecurity());
        }

        /** First on the endpoint: refuses traffic before anything reads the body. */
        @Bean
        org.springframework.boot.web.servlet.FilterRegistrationBean<SnoakFirewall> snoakFirewall(PythonProperties props, SecurityGuard guard,
                org.springframework.core.env.Environment env) {
            if (containerRewritesRemoteAddress(env) && !props.getFirewall().isTrustContainerForwarding()) {
                throw new IllegalStateException("snoak.python.web.enabled=true while the servlet container rewrites the client "
                        + "address from forwarded headers (server.forward-headers-strategy, or its cloud-platform default): "
                        + "the firewall and IPS would trust addresses that clients choose. Set server.forward-headers-strategy=none "
                        + "and list your proxies in snoak.python.firewall.trusted-proxies, or accept the container's rewriting "
                        + "with snoak.python.firewall.trust-container-forwarding=true");
            }
            var reg = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(new SnoakFirewall(props, guard));
            reg.addUrlPatterns(props.getWeb().getPath());
            reg.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE);
            return reg;
        }

        @Bean
        org.springframework.boot.web.servlet.FilterRegistrationBean<BodyLimitFilter> snoakBodyLimit(PythonProperties props) {
            var reg = new org.springframework.boot.web.servlet.FilterRegistrationBean<>(
                    new BodyLimitFilter(props.getWeb().getMaxBodyBytes()));
            reg.addUrlPatterns(props.getWeb().getPath());
            reg.setOrder(org.springframework.core.Ordered.HIGHEST_PRECEDENCE + 1);
            return reg;
        }

        /** Mirrors Spring Boot's own decision: an explicit strategy wins, else the detected cloud platform's default. */
        static boolean containerRewritesRemoteAddress(org.springframework.core.env.Environment env) {
            String strategy = env.getProperty("server.forward-headers-strategy");
            if (strategy != null && !strategy.isBlank()) return !strategy.trim().equalsIgnoreCase("none");
            org.springframework.boot.cloud.CloudPlatform platform = org.springframework.boot.cloud.CloudPlatform.getActive(env);
            return platform != null && platform.isUsingForwardHeaders();
        }

        @Bean
        PythonController pythonController(ResilientPythonExecutor executor, PythonProperties props, SecurityGuard guard) {
            if (props.getWeb().getApiKey() == null || props.getWeb().getApiKey().isEmpty()) {
                System.getLogger(PythonController.class.getName()).log(System.Logger.Level.WARNING,
                        "snoak.python.web.enabled=true without snoak.python.web.api-key: the endpoint executes caller-supplied code "
                                + "and is UNAUTHENTICATED; set an api-key or protect it with Spring Security");
            }
            return new PythonController(executor, props, guard);
        }
    }
}
