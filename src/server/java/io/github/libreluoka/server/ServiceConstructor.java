package io.github.libreluoka.server;

import java.lang.reflect.Constructor;

final class ServiceConstructor {
    private ServiceConstructor() {}

    static Object instantiateNoArg(Class<?> type) throws Exception {
        Constructor<?> constructor = type.getDeclaredConstructor();
        constructor.setAccessible(true);
        return constructor.newInstance();
    }

    static Object instantiateWithArgument(
            Class<?> type, Class<?> argumentType, Object argument) throws Exception {
        Constructor<?> constructor = type.getDeclaredConstructor(argumentType);
        constructor.setAccessible(true);
        return constructor.newInstance(argument);
    }

    static Object instantiateWithArgumentOrNoArg(
            Class<?> type, Class<?> argumentType, Object argument) throws Exception {
        try {
            return instantiateWithArgument(type, argumentType, argument);
        } catch (NoSuchMethodException ignored) {
            return instantiateNoArg(type);
        }
    }
}
