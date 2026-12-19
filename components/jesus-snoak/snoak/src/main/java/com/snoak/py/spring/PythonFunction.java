package com.snoak.py.spring;

import java.lang.annotation.Documented;
import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;

/**
 * Exposes a Spring bean method to Python scripts under the given name.
 * The method may take any number of parameters (script values are passed positionally, with
 * Long/Double/String/Boolean/List/Map types) and may return a value or void.
 */
@Documented
@Retention(RetentionPolicy.RUNTIME)
@Target(ElementType.METHOD)
public @interface PythonFunction {
    /** Name visible to scripts; defaults to the Java method name. */
    String value() default "";
}
