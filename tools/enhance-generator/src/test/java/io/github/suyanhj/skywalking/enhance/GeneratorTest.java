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
        for(String invalid:Arrays.asList("query(","query)","query(int,)","query(,int)","query(int)(long)")) {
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
    @Test(expected=IllegalArgumentException.class) public void sensitiveStringsRejected() {
        plan("capture_values: true\nrules:\n  - classes: example.UserService\n    methods: 'format(string)'\n    tags: {value: 'arg[0]'}\n");
    }
    @Test(expected=IllegalArgumentException.class) public void tagsDefaultOff() {
        plan("rules:\n  - classes: example.UserService\n    methods: 'query(int)'\n    tags: {count: 'arg[0]'}\n");
    }
    @Test public void explicitPrimitiveTag() {
        Generator.Plan p=plan("capture_values: true\nrules:\n  - classes: example.UserService\n    methods: 'query(int)'\n    tags: {count: 'arg[0]'}\n");
        assertEquals("arg[0]",p.custom.get("example.UserService").methods.get("query(int.class)").tags.get("count"));
    }
}
