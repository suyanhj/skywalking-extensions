// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.enhance;

import java.util.*;
import org.junit.Test;
import org.objectweb.asm.Opcodes;
import org.yaml.snakeyaml.Yaml;
import static org.junit.Assert.*;

public class GeneratorTest {
    private Bytecode.Method method(String name,String desc,int access) {
        Bytecode.Method m=new Bytecode.Method();
        m.name=name; m.desc=desc; m.access=access; return m;
    }
    private Map<String,Bytecode.Clazz> classes() {
        Bytecode.Clazz c=new Bytecode.Clazz();
        c.name="example.UserService"; c.access=Opcodes.ACC_PUBLIC;
        c.annotations.add("Lorg/springframework/stereotype/Service;");
        c.methods.add(method("query","(I)I",Opcodes.ACC_PUBLIC));
        c.methods.add(method("query","(Ljava/lang/Long;)I",Opcodes.ACC_PUBLIC));
        c.methods.add(method("format","(Ljava/lang/String;)Ljava/lang/String;",Opcodes.ACC_PUBLIC));
        return Collections.singletonMap(c.name,c);
    }
    private Generator.Plan plan(String rules) {
        return Generator.plan(new Yaml().load("enabled: true\n"+rules),classes());
    }
    @Test public void shortTypesAndOverloads() {
        Generator.Plan p=plan("rules:\n  - classes: example.UserService\n    methods: query\n");
        assertEquals(2,p.methods);
        assertTrue(p.custom.get("example.UserService").methods.containsKey("query(int.class)"));
        assertTrue(p.custom.get("example.UserService").methods.containsKey("query(java.lang.Long)"));
        assertEquals(1,plan("rules:\n  - classes: example.UserService\n    methods: 'query(Long)'\n").methods);
        assertEquals(1,plan("rules:\n  - classes: example.UserService\n    methods: 'format(string)'\n").methods);
        assertTrue(Generator.methodMatches(Collections.singletonList("array(int[])"),method("array","([I)V",0)));
    }
    @Test public void genericAndVarargsUseErasedJvmTypes() {
        Map<String,Bytecode.Clazz> classes=classes();
        Bytecode.Clazz c=classes.get("example.UserService");
        c.methods.add(method("process","(Ljava/util/List;)V",Opcodes.ACC_PUBLIC));
        c.methods.add(method("process","(Ljava/util/Map;[Ljava/lang/String;)V",Opcodes.ACC_PUBLIC|Opcodes.ACC_VARARGS));
        c.methods.add(method("array","([Ljava/util/List;)V",Opcodes.ACC_PUBLIC));
        c.methods.add(method("sum","([I)I",Opcodes.ACC_PUBLIC|Opcodes.ACC_VARARGS));
        String rules="enabled: true\nrules:\n  - classes: example.UserService\n"
            +"    methods: ['process(List<String>)', 'process(Map<String, List<Long>>, string...)',"
            +" 'array(List<? extends Number>[])', 'sum(int...)']\n";
        Generator.Plan p=Generator.plan(new Yaml().load(rules),classes);
        Set<String> signatures=p.custom.get(c.name).methods.keySet();
        assertEquals(new TreeSet<>(Arrays.asList("process(java.util.List)",
            "process(java.util.Map,[Ljava.lang.String;)","array([Ljava.util.List;)","sum([I)")),signatures);
        assertTrue(p.warnings.isEmpty());
        // Generic arguments are intentionally not compared, and varargs use array signatures.
        assertTrue(Generator.methodMatches(Collections.singletonList("process(List<Integer>)"),c.methods.get(3)));
        assertTrue(Generator.methodMatches(Collections.singletonList("sum(int[])"),c.methods.get(6)));
        assertTrue(Generator.methodMatches(Collections.singletonList("sum(int...)"),method("sum","([I)I",0)));
        assertFalse(Generator.methodMatches(Collections.singletonList("query(Integer)"),c.methods.get(0)));
        Generator.Plan excluded=Generator.plan(new Yaml().load(rules+
            "    exclude: {methods: ['process(Map<String, List<Long>>, String[])']}\n"),classes);
        assertEquals(3,excluded.methods);
        assertFalse(excluded.custom.get(c.name).methods.containsKey("process(java.util.Map,[Ljava.lang.String;)"));
        assertTrue(excluded.warnings.isEmpty());
    }
    @Test public void listenerMethodsFollowOnlyUserRules() {
        Map<String,Bytecode.Clazz> classes=classes();
        Bytecode.Clazz c=classes.get("example.UserService");
        Bytecode.Method listener=method("handle","()V",Opcodes.ACC_PUBLIC);
        listener.annotations.add("Lorg/springframework/context/event/EventListener;");
        Bytecode.Method tx=method("afterCommit","()V",Opcodes.ACC_PUBLIC);
        tx.annotations.add("Lorg/springframework/transaction/event/TransactionalEventListener;");
        c.methods.add(listener);
        c.methods.add(tx);
        c.methods.add(method("onApplicationEvent","()V",Opcodes.ACC_PUBLIC));
        String rules="enabled: true\nrules:\n  - classes: example.UserService\n";
        Generator.Plan all=Generator.plan(new Yaml().load(rules),classes);
        assertEquals(6,all.methods);
        assertTrue(all.spring.contains(c.name));
        Generator.Plan excluded=Generator.plan(new Yaml().load(rules+"    exclude: {methods: [handle, afterCommit, onApplicationEvent]}\n"),classes);
        assertEquals(3,excluded.methods);
        assertTrue(excluded.spring.isEmpty());
        assertTrue(excluded.custom.containsKey(c.name));
    }
    @Test public void partialMatchReportsOnlyUnmatchedIncludes() {
        Generator.Plan p=plan("rules:\n  - classes: example.UserService\n    methods: [query, 'query(int)', missing, 'query(string)']\n");
        assertEquals(2,p.methods);
        assertEquals(2,p.warnings.size());
        assertTrue(p.warnings.get(0).contains("'missing'"));
        assertTrue(p.warnings.get(1).contains("'query(string)'"));
        assertTrue(p.warnings.get(0).contains("Rule 1"));
    }
    @Test public void exclusionsDoNotProduceFalseWarnings() {
        Generator.Plan p=plan("rules:\n  - classes: example.UserService\n    methods: [query, format]\n    exclude: {methods: [format, absent]}\n");
        assertEquals(2,p.methods);
        assertTrue(p.warnings.isEmpty());
    }
    @Test public void malformedSignaturesFailEvenAfterValidMatch() {
        for(String invalid:Arrays.asList("query(","query)","query(int,)","query(,int)","query(int)(long)",
            "query(List<String)","query(List<String>>)", "query(List<>)","query(Map<,String>)",
            "query(Map<String,>)","query(int...,long)","query(...)")) {
            try {
                plan("rules:\n  - classes: example.UserService\n    methods: [query, '"+invalid+"']\n");
                fail("Accepted malformed signature: "+invalid);
            } catch(IllegalArgumentException ex) {
                assertTrue(ex.getMessage().contains("Invalid method signature: "+invalid));
            }
        }
        try {
            plan("rules:\n  - classes: example.UserService\n    methods: query\n    exclude: {methods: ['format(string,)']}\n");
            fail("Accepted malformed exclusion");
        } catch(IllegalArgumentException ex) {
            assertTrue(ex.getMessage().contains("Invalid method signature"));
        }
    }
    @Test(expected=IllegalArgumentException.class) public void entirelyUnmatchedRuleFails() {
        plan("rules:\n  - classes: example.UserService\n    methods: missing\n");
    }
    @Test public void exclusiveClassAssignment() {
        assertTrue(plan("rules:\n  - classes: example.UserService\n").spring.contains("example.UserService"));
        Generator.Plan p=plan("rules:\n  - classes: example.UserService\n  - classes: example.UserService\n    methods: 'query(int)'\n");
        assertTrue(p.spring.isEmpty());
        assertEquals(3,p.methods);
    }
    @Test public void scalarTagsAreExplicitAndNative() {
        Generator.Plan p=plan("capture_values: true\nrules:\n  - classes: example.UserService\n    methods: 'format(string)'\n    tags: {label: 'arg[0]', result: returnedObj}\n");
        assertEquals("arg[0]",p.custom.get("example.UserService").methods.get("format(java.lang.String)").tags.get("label"));
        assertEquals("returnedObj",p.custom.get("example.UserService").methods.get("format(java.lang.String)").tags.get("result"));
        Generator.Plan boxed=plan("capture_values: true\nrules:\n  - classes: example.UserService\n    methods: 'query(Long)'\n    tags: {count: 'arg[0]'}\n");
        assertEquals("arg[0]",boxed.custom.get("example.UserService").methods.get("query(java.lang.Long)").tags.get("count"));
    }
    @Test public void unsafeOrInvalidTagsRejected() {
        for(String tags:Arrays.asList("{password: 'arg[0]'}","{value: 'arg[0].getBytes()'}",
            "{value: 'arg[1]'}","{value: 'arg[00]'}")) {
            try {
                plan("capture_values: true\nrules:\n  - classes: example.UserService\n    methods: 'format(string)'\n    tags: "+tags+"\n");
                fail("Accepted invalid tag: "+tags);
            } catch(IllegalArgumentException expected) {
                // Native direct scalar expressions only.
            }
        }
        Map<String,Bytecode.Clazz> classes=classes();
        classes.get("example.UserService").methods.add(method("objects","(Ljava/lang/Object;[I)V",Opcodes.ACC_PUBLIC));
        for(String expression:Arrays.asList("arg[0]","arg[1]","returnedObj")) {
            try {
                Generator.plan(new Yaml().load("enabled: true\ncapture_values: true\nrules:\n  - classes: example.UserService\n    methods: objects\n    tags: {value: '"+expression+"'}\n"),classes);
                fail("Accepted non-scalar: "+expression);
            } catch(IllegalArgumentException expected) {
                // Object, array and void are not scalar values.
            }
        }
    }
    @Test(expected=IllegalArgumentException.class) public void tagsDefaultOff() {
        plan("rules:\n  - classes: example.UserService\n    methods: 'query(int)'\n    tags: {count: 'arg[0]'}\n");
    }
    @Test public void explicitPrimitiveTag() {
        Generator.Plan p=plan("capture_values: true\nrules:\n  - classes: example.UserService\n    methods: 'query(int)'\n    tags: {count: 'arg[0]'}\n");
        assertEquals("arg[0]",p.custom.get("example.UserService").methods.get("query(int.class)").tags.get("count"));
    }
}
