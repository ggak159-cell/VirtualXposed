package mirror;

import java.lang.reflect.Field;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;

import static mirror.RefStaticMethod.getProtoType;

@SuppressWarnings("unchecked")
public class RefMethod<T> {
    private Method method;

    public RefMethod(Class<?> cls, Field field) throws NoSuchMethodException {
        if (field.isAnnotationPresent(MethodParams.class)) {
            Class<?>[] types = field.getAnnotation(MethodParams.class).value();
            for (int i = 0; i < types.length; i++) {
                Class<?> clazz = types[i];
                if (clazz.getClassLoader() == getClass().getClassLoader()
                        && clazz.getName().startsWith("mirror.")) {
                    try {
                        Class.forName(clazz.getName());
                        Class<?> realClass = (Class<?>) clazz.getField("TYPE").get(null);
                        types[i] = realClass;
                    } catch (Throwable e) {
                        throw new RuntimeException(e);
                    }
                }
            }
            this.method = cls.getDeclaredMethod(field.getName(), types);
            this.method.setAccessible(true);
        } else if (field.isAnnotationPresent(MethodReflectParams.class)) {
            String[] typeNames = field.getAnnotation(MethodReflectParams.class).value();
            Class<?>[] types = new Class<?>[typeNames.length];
            for (int i = 0; i < typeNames.length; i++) {
                Class<?> type = getProtoType(typeNames[i]);
                if (type == null) {
                    try {
                        type = Class.forName(typeNames[i]);
                    } catch (ClassNotFoundException e) {
                        if ("android.content.pm.PackageUserState".equals(typeNames[i])) {
                            try {
                                type = Class.forName("android.content.pm.pkg.FrameworkPackageUserState");
                            } catch (ClassNotFoundException ignored) {
                            }
                        }
                    }
                }
                types[i] = type;
            }
            boolean allTypesResolved = true;
            for (Class<?> t : types) {
                if (t == null) {
                    allTypesResolved = false;
                    break;
                }
            }
            if (allTypesResolved) {
                try {
                    this.method = cls.getDeclaredMethod(field.getName(), types);
                } catch (Exception ignored) {
                }
            }
            if (this.method == null) {
                for (Method m : cls.getDeclaredMethods()) {
                    if (m.getName().equals(field.getName()) && m.getParameterTypes().length == typeNames.length) {
                        boolean compatible = true;
                        Class<?>[] paramTypes = m.getParameterTypes();
                        for (int j = 0; j < paramTypes.length; j++) {
                            if (types[j] != null && !paramTypes[j].isAssignableFrom(types[j])
                                    && !types[j].isAssignableFrom(paramTypes[j])) {
                                compatible = false;
                                break;
                            }
                        }
                        if (compatible) {
                            this.method = m;
                            break;
                        }
                    }
                }
            }
            if (this.method != null) {
                this.method.setAccessible(true);
            }
        }
        else {
            for (Method method : cls.getDeclaredMethods()) {
                if (method.getName().equals(field.getName())) {
                    this.method = method;
                    this.method.setAccessible(true);
                    break;
                }
            }
        }
        if (this.method == null) {
            throw new NoSuchMethodException(field.getName());
        }
    }

    public T call(Object receiver, Object... args) {
        if (this.method == null) {
            return null;
        }
        try {
            return (T) this.method.invoke(receiver, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() != null) {
                e.getCause().printStackTrace();
            } else {
                e.printStackTrace();
            }
        } catch (Throwable e) {
            e.printStackTrace();
        }
        return null;
    }

    public T callWithException(Object receiver, Object... args) throws Throwable {
        if (this.method == null) {
            throw new NoSuchMethodException("Target instance method is unresolved.");
        }
        try {
            return (T) this.method.invoke(receiver, args);
        } catch (InvocationTargetException e) {
            if (e.getCause() != null) {
                throw e.getCause();
            }
            throw e;
        }
    }

    public Class<?>[] paramList() {
        return method != null ? method.getParameterTypes() : new Class<?>[0];
    }
}