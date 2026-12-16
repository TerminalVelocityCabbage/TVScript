package com.terminalvelocitycabbage.tvscript;

import org.junit.jupiter.api.extension.ExtendWith;
import org.junit.jupiter.api.extension.ExtensionContext;
import org.junit.jupiter.api.extension.InvocationInterceptor;
import org.junit.jupiter.api.extension.ReflectiveInvocationContext;
import org.opentest4j.AssertionFailedError;
import org.opentest4j.TestAbortedException;

import java.lang.annotation.ElementType;
import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.lang.annotation.Target;
import java.lang.reflect.Method;

/**
 * Marks a test for part of the spec that isn't implemented yet. The test still runs: while it fails it's reported as skipped, and
 * once it passes it fails the build until this annotation is removed.
 */
@Target(ElementType.METHOD)
@Retention(RetentionPolicy.RUNTIME)
@ExtendWith(Incomplete.Extension.class)
@interface Incomplete {

    /** What is missing, matching the README's "Decided but not implemented yet" list */
    String value();

    class Extension implements InvocationInterceptor {
        @Override
        public void interceptTestMethod(Invocation<Void> invocation, ReflectiveInvocationContext<Method> method, ExtensionContext context) {
            String missing = method.getExecutable().getAnnotation(Incomplete.class).value();
            try {
                invocation.proceed();
            } catch (Throwable failure) {
                throw new TestAbortedException("Incomplete: " + missing + ". Currently: " + failure, failure);
            }
            throw new AssertionFailedError("This passes now, so remove @Incomplete(\"" + missing + "\")");
        }
    }
}
