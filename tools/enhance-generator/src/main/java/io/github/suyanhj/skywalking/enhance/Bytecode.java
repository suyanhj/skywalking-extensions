// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.enhance;

import java.io.*;
import java.nio.file.*;
import java.util.*;
import java.util.jar.*;
import java.util.zip.*;
import java.util.stream.Stream;
import org.objectweb.asm.*;

final class Bytecode {
    static final Set<String> SPRING = new HashSet<>(Arrays.asList(
        "Lorg/springframework/stereotype/Service;",
        "Lorg/springframework/stereotype/Component;",
        "Lorg/springframework/stereotype/Repository;",
        "Lorg/springframework/context/annotation/Bean;"));
    static final class Clazz {
        String name;
        int access;
        final Set<String> annotations = new HashSet<>();
        final List<Method> methods = new ArrayList<>();
        boolean spring() {
            return annotations.stream().filter(SPRING::contains).count() == 1;
        }
        boolean excluded() {
            return (access & (Opcodes.ACC_INTERFACE | Opcodes.ACC_ANNOTATION | Opcodes.ACC_ENUM
                | Opcodes.ACC_SYNTHETIC)) != 0 || annotations.stream().anyMatch(a ->
                a.startsWith("Lorg/springframework/web/bind/annotation/RestController;")
                || a.equals("Lorg/springframework/stereotype/Controller;")
                || a.equals("Lorg/springframework/context/annotation/Configuration;"));
        }
    }
    static final class Method {
        String name, desc;
        int access;
        final Set<String> annotations = new HashSet<>();
        boolean statik() { return (access & Opcodes.ACC_STATIC) != 0; }
        boolean springPublic() { return !statik() && (access & Opcodes.ACC_PUBLIC) != 0 && !name.startsWith("<"); }
        boolean eligible(boolean ordinaryEvents, boolean transactionalEvents, Map<String,Clazz> classes) {
            boolean tx = hasAnnotation(annotations, "Lorg/springframework/transaction/event/TransactionalEventListener;", classes, new HashSet<>());
            if (transactionalEvents && tx) return false;
            if (ordinaryEvents && !tx
                && hasAnnotation(annotations, "Lorg/springframework/context/event/EventListener;", classes, new HashSet<>())) return false;
            // A name alone cannot distinguish ordinary and programmatic transactional listeners.
            if ((ordinaryEvents || transactionalEvents) && name.equals("onApplicationEvent")) return false;
            return !name.startsWith("<") && (access & (Opcodes.ACC_ABSTRACT | Opcodes.ACC_NATIVE
                | Opcodes.ACC_SYNTHETIC | Opcodes.ACC_BRIDGE)) == 0
                && !Arrays.asList("toString","equals","hashCode","getClass","clone","finalize",
                    "getSkyWalkingDynamicField","setSkyWalkingDynamicField").contains(name)
                && annotations.stream().noneMatch(a -> a.equals("Lorg/apache/skywalking/apm/toolkit/trace/Trace;")
                    || a.startsWith("Lorg/springframework/web/bind/annotation/")
                    || a.equals("Lorg/springframework/scheduling/annotation/Async;")
                    || a.equals("Lorg/springframework/scheduling/annotation/Scheduled;"));
        }
        String signature() {
            StringJoiner j = new StringJoiner(",",name+"(",")");
            for (Type t : Type.getArgumentTypes(desc)) j.add(official(t));
            return j.toString();
        }
    }
    private static boolean hasAnnotation(Set<String> annotations, String target,
                                         Map<String,Clazz> classes, Set<String> visited) {
        if (annotations.contains(target)) return true;
        for (String annotation : annotations) {
            if (!visited.add(annotation)) continue;
            Clazz type = classes.get(Type.getType(annotation).getClassName());
            if (type != null && hasAnnotation(type.annotations, target, classes, visited)) return true;
        }
        return false;
    }

    static String official(Type t) {
        if (t.getSort() == Type.ARRAY) return t.getDescriptor().replace('/','.');
        if (t.getSort() == Type.OBJECT) return t.getClassName();
        return t.getClassName()+".class";
    }
    static Map<String,Clazz> scan(List<Path> inputs, boolean dependencies) throws IOException {
        Map<String,Clazz> result = new TreeMap<>();
        for (Path input : inputs) {
            if (Files.isDirectory(input)) {
                try (Stream<Path> paths = Files.walk(input)) {
                    for (Iterator<Path> it = paths.sorted().iterator(); it.hasNext();) {
                        Path p = it.next();
                        if (Files.isRegularFile(p) && p.toString().endsWith(".class"))
                            try (InputStream in = Files.newInputStream(p)) { read(in,result); }
                    }
                }
            } else {
                try (JarFile jar = new JarFile(input.toFile())) {
                    Enumeration<JarEntry> entries = jar.entries();
                    while (entries.hasMoreElements()) {
                        JarEntry entry = entries.nextElement();
                        String name = entry.getName();
                        if (classEntry(name)) {
                            try (InputStream in = jar.getInputStream(entry)) { read(in,result); }
                        } else if (dependencies && (name.startsWith("BOOT-INF/lib/") || name.startsWith("WEB-INF/lib/")) && name.endsWith(".jar")) {
                            try (ZipInputStream in = new ZipInputStream(jar.getInputStream(entry))) {
                                ZipEntry inner;
                                while ((inner = in.getNextEntry()) != null) {
                                    if (classEntry(inner.getName())) read(in,result);
                                    in.closeEntry();
                                }
                            }
                        }
                    }
                }
            }
        }
        return result;
    }
    private static boolean classEntry(String name) {
        return name.endsWith(".class") && !name.startsWith("META-INF/")
            && !name.startsWith("org/springframework/boot/loader/")
            && !name.endsWith("module-info.class") && !name.endsWith("package-info.class");
    }
    private static void read(InputStream in, Map<String,Clazz> result) throws IOException {
        Clazz c = new Clazz();
        ClassReader reader = new ClassReader(in);
        reader.accept(new ClassVisitor(Opcodes.ASM9) {
            public void visit(int v,int a,String n,String s,String parent,String[] interfaces) {
                c.name=n.replace('/','.'); c.access=a;
            }
            public AnnotationVisitor visitAnnotation(String desc,boolean visible) {
                c.annotations.add(desc); return null;
            }
            public MethodVisitor visitMethod(int access,String name,String desc,String sig,String[] ex) {
                Method m=new Method(); m.access=access; m.name=name; m.desc=desc; c.methods.add(m);
                return new MethodVisitor(Opcodes.ASM9) {
                    public AnnotationVisitor visitAnnotation(String d,boolean visible) {
                        m.annotations.add(d); return null;
                    }
                };
            }
        },ClassReader.SKIP_CODE|ClassReader.SKIP_DEBUG|ClassReader.SKIP_FRAMES);
        if (c.name.endsWith("module-info") || c.name.endsWith("package-info")) return;
        if (result.putIfAbsent(c.name,c)!=null)
            throw new IllegalArgumentException("Duplicate class in inputs: "+c.name);
    }
}
