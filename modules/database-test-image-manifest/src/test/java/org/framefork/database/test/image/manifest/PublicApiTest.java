package org.framefork.database.test.image.manifest;

import static org.assertj.core.api.Assertions.assertThat;

import java.io.IOException;
import java.io.InputStream;
import java.lang.module.ModuleDescriptor;
import java.lang.reflect.Executable;
import java.lang.reflect.Field;
import java.lang.reflect.GenericArrayType;
import java.lang.reflect.Method;
import java.lang.reflect.Modifier;
import java.lang.reflect.ParameterizedType;
import java.lang.reflect.RecordComponent;
import java.lang.reflect.Type;
import java.lang.reflect.TypeVariable;
import java.lang.reflect.WildcardType;
import java.net.URISyntaxException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.ArrayList;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Set;
import java.util.stream.Stream;
import org.junit.jupiter.api.Test;

/** The public package is the library's contract: no type of the internal package, and no type of a JSON library, may appear in it. */
class PublicApiTest
{

    @Test
    void thePublicApiHoldsOnlyItsOwnAndJdkTypes() throws IOException, URISyntaxException, ClassNotFoundException
    {
        List<String> offenders = new ArrayList<>();
        Set<Class<?>> types = publicTypes();
        assertThat(types).containsExactlyInAnyOrder(DatabaseTestImageManifest.class, Engine.class, Image.class, Credentials.class, Database.class, ManifestException.class);
        for (Class<?> type : types) {
            Type superclass = type.getGenericSuperclass();
            if (superclass != null) {
                check(type.getName() + " extends", superclass, offenders);
            }
            for (Type implemented : type.getGenericInterfaces()) {
                check(type.getName() + " implements", implemented, offenders);
            }
            for (Field field : type.getDeclaredFields()) {
                if (Modifier.isPublic(field.getModifiers()) || Modifier.isProtected(field.getModifiers())) {
                    check(type.getName() + "." + field.getName(), field.getGenericType(), offenders);
                }
            }
            List<Executable> executables = new ArrayList<>(List.of(type.getDeclaredConstructors()));
            executables.addAll(List.of(type.getDeclaredMethods()));
            for (Executable executable : executables) {
                if (!Modifier.isPublic(executable.getModifiers()) && !Modifier.isProtected(executable.getModifiers())) {
                    continue;
                }
                String where = type.getName() + "." + executable.getName();
                if (executable instanceof Method method) {
                    check(where + " returns", method.getGenericReturnType(), offenders);
                }
                for (Type parameter : executable.getGenericParameterTypes()) {
                    check(where + " takes", parameter, offenders);
                }
                for (Type thrown : executable.getGenericExceptionTypes()) {
                    check(where + " throws", thrown, offenders);
                }
            }
            RecordComponent[] components = type.getRecordComponents();
            if (components != null) {
                for (RecordComponent component : components) {
                    check(type.getName() + "." + component.getName(), component.getGenericType(), offenders);
                }
            }
        }
        assertThat(offenders).isEmpty();
    }

    @Test
    void theModuleExportsOnlyThePublicPackage() throws IOException, URISyntaxException
    {
        Path root = Path.of(DatabaseTestImageManifest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        ModuleDescriptor descriptor;
        try (InputStream input = Files.newInputStream(root.resolve("module-info.class"))) {
            descriptor = ModuleDescriptor.read(input);
        }
        assertThat(descriptor.exports()).extracting(ModuleDescriptor.Exports::source).containsExactly("org.framefork.database.test.image.manifest");
        assertThat(descriptor.exports()).allSatisfy(exports -> assertThat(exports.isQualified()).isFalse());
        assertThat(descriptor.opens()).isEmpty();
    }

    @Test
    void theModuleNeedsNoJsonLibrary() throws IOException, URISyntaxException
    {
        Path root = Path.of(DatabaseTestImageManifest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        ModuleDescriptor descriptor;
        try (InputStream input = Files.newInputStream(root.resolve("module-info.class"))) {
            descriptor = ModuleDescriptor.read(input);
        }
        assertThat(descriptor.requires())
            .filteredOn(requires -> !requires.modifiers().contains(ModuleDescriptor.Requires.Modifier.STATIC))
            .extracting(ModuleDescriptor.Requires::name)
            .containsExactlyInAnyOrder("java.base", "org.jspecify");
        assertThat(descriptor.requires())
            .filteredOn(requires -> requires.modifiers().contains(ModuleDescriptor.Requires.Modifier.STATIC))
            .extracting(ModuleDescriptor.Requires::name)
            .containsExactlyInAnyOrder("com.fasterxml.jackson.databind", "tools.jackson.databind", "com.google.gson");
    }

    private static Set<Class<?>> publicTypes() throws IOException, URISyntaxException, ClassNotFoundException
    {
        Path root = Path.of(DatabaseTestImageManifest.class.getProtectionDomain().getCodeSource().getLocation().toURI());
        Path packageDirectory = root.resolve(DatabaseTestImageManifest.class.getPackageName().replace('.', '/'));
        Set<Class<?>> types = new LinkedHashSet<>();
        try (Stream<Path> files = Files.list(packageDirectory)) {
            for (Path file : files.filter(path -> path.toString().endsWith(".class")).sorted().toList()) {
                String name = file.getFileName().toString();
                Class<?> type = Class.forName(DatabaseTestImageManifest.class.getPackageName() + "." + name.substring(0, name.length() - ".class".length()));
                if (Modifier.isPublic(type.getModifiers())) {
                    types.add(type);
                }
            }
        }
        return types;
    }

    private static void check(String where, Type type, List<String> offenders)
    {
        switch (type) {
            case Class<?> plain when plain.isArray() -> check(where, plain.getComponentType(), offenders);
            case Class<?> plain -> {
                String name = plain.getName();
                boolean own = name.startsWith("org.framefork.database.test.image.manifest.") && !name.startsWith("org.framefork.database.test.image.manifest.internal.");
                if (!plain.isPrimitive() && !own && !name.startsWith("java.")) {
                    offenders.add(where + " " + name);
                }
            }
            case ParameterizedType parameterized -> {
                check(where, parameterized.getRawType(), offenders);
                for (Type argument : parameterized.getActualTypeArguments()) {
                    check(where, argument, offenders);
                }
            }
            case GenericArrayType array -> check(where, array.getGenericComponentType(), offenders);
            case WildcardType wildcard -> {
                Stream.of(wildcard.getUpperBounds()).forEach(bound -> check(where, bound, offenders));
                Stream.of(wildcard.getLowerBounds()).forEach(bound -> check(where, bound, offenders));
            }
            case TypeVariable<?> variable -> Stream.of(variable.getBounds()).forEach(bound -> check(where, bound, offenders));
            default -> offenders.add(where + " " + type);
        }
    }
}
