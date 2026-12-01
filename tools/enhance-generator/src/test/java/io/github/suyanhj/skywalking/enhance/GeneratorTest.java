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
        return Generator.plan(new Yaml().load("enabled: true\n"+rules),classes(),new AgentSettings(true,true));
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
    @Test public void eventCoverageControlsExclusion() {
        Map<String,Bytecode.Clazz> classes=classes();
        Bytecode.Clazz c=classes.get("example.UserService");
        Bytecode.Method listener=method("handle","()V",Opcodes.ACC_PUBLIC);
        listener.annotations.add("Lorg/springframework/context/event/EventListener;");
        Bytecode.Method tx=method("afterCommit","()V",Opcodes.ACC_PUBLIC);
        tx.annotations.add("Lorg/springframework/transaction/event/TransactionalEventListener;");
        c.methods.add(listener);
        c.methods.add(tx);
        String rules="enabled: true\nrules:\n  - classes: example.UserService\n";
        Generator.Plan defaults=Generator.plan(new Yaml().load(rules),classes,new AgentSettings(true,true));
        assertEquals(3,defaults.methods);
        assertTrue(defaults.spring.isEmpty());
        Generator.Plan off=Generator.plan(new Yaml().load(rules),classes,new AgentSettings(false,false));
        assertEquals(5,off.methods);
        assertTrue(off.spring.contains(c.name));
        Generator.Plan ordinaryOff=Generator.plan(new Yaml().load(rules),classes,new AgentSettings(false,true));
        assertEquals(4,ordinaryOff.methods);
        assertTrue(ordinaryOff.custom.get(c.name).methods.containsKey("handle()"));
        assertFalse(ordinaryOff.custom.get(c.name).methods.containsKey("afterCommit()"));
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
