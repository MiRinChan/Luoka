package io.github.libreluoka.server;

public final class ServiceConstructorTest {
    private static final class PrivateNoArg {
        private PrivateNoArg() {}
    }

    private static final class ContextOnly {
        final String value;

        private ContextOnly(String value) {
            this.value = value;
        }
    }

    private static final class BothConstructors {
        final String selected;

        private BothConstructors() {
            selected = "no-arg";
        }

        private BothConstructors(String value) {
            selected = value;
        }
    }

    public static void main(String[] args) throws Exception {
        Object noArg = ServiceConstructor.instantiateNoArg(PrivateNoArg.class);
        check(noArg instanceof PrivateNoArg, "private no-arg constructor is accessible");

        Object withContext = ServiceConstructor.instantiateWithArgument(
                ContextOnly.class, String.class, "context");
        check(withContext instanceof ContextOnly, "context constructor is selected");
        check("context".equals(((ContextOnly) withContext).value),
                "context argument is passed through");

        Object preferred = ServiceConstructor.instantiateWithArgumentOrNoArg(
                BothConstructors.class, String.class, "context");
        check("context".equals(((BothConstructors) preferred).selected),
                "argument constructor is preferred over no-arg");

        Object fallback = ServiceConstructor.instantiateWithArgumentOrNoArg(
                PrivateNoArg.class, String.class, "unused");
        check(fallback instanceof PrivateNoArg,
                "no-arg constructor remains a fallback when argument constructor is absent");

        try {
            ServiceConstructor.instantiateNoArg(ContextOnly.class);
            throw new AssertionError("missing no-arg constructor was accepted");
        } catch (NoSuchMethodException expected) {
        }

        System.out.println("ServiceConstructorTest passed");
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
