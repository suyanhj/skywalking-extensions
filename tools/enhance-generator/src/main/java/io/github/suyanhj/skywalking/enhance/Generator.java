// SPDX-License-Identifier: Apache-2.0
package io.github.suyanhj.skywalking.enhance;

import java.io.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.util.*;
import java.util.regex.Pattern;
import javax.xml.stream.*;
import org.objectweb.asm.Type;
import org.yaml.snakeyaml.*;
import org.yaml.snakeyaml.constructor.SafeConstructor;

public final class Generator {
    private static final String AUTO="auto", SPRING="spring-annotation", CUSTOM="customize-enhance";
    static final class Selection {
        final Bytecode.Clazz clazz;
        final Map<String,Entry> methods=new TreeMap<>();
        boolean custom, spring;
        Selection(Bytecode.Clazz c) { clazz=c; }
    }
    static final class Entry {
        final Bytecode.Method method;
        final Map<String,String> tags;
        final String operation;
        Entry(Bytecode.Method m,Map<String,String> t,String o) { method=m; tags=t; operation=o; }
    }
    static final class Plan {
        final Map<String,Selection> custom=new TreeMap<>();
        final Set<String> spring=new TreeSet<>();
        final List<String> warnings=new ArrayList<>();
        int methods;
    }
    public static void main(String[] args) {
        try {
            Path config=null,output=null;
            List<Path> inputs=new ArrayList<>();
            boolean dry=false;
            for(int i=0;i<args.length;i++) {
                switch(args[i]) {
                    case "--jar": case "--classes": inputs.add(Paths.get(args[++i])); break;
                    case "--config": config=Paths.get(args[++i]); break;
                    case "--output": output=Paths.get(args[++i]); break;
                    case "--dry-run": dry=true; break;
                    case "--help": usage(); return;
                    default: throw new IllegalArgumentException("Unknown option: "+args[i]);
                }
            }
            if(config==null||inputs.isEmpty()||(!dry&&output==null)) throw new IllegalArgumentException("Missing required options");
            LoaderOptions options=new LoaderOptions();
            options.setAllowDuplicateKeys(false);
            options.setMaxAliasesForCollections(0);
            Object parsed;
            try(InputStream in=Files.newInputStream(config)) {
                parsed=new Yaml(new SafeConstructor(options)).load(in);
            }
            Map<?,?> cfg=map(parsed);
            keys(cfg,"enabled","mode","include_dependencies","max_classes","max_methods","capture_values","rules");
            boolean enabled=bool(cfg,"enabled",false);
            Map<String,Bytecode.Clazz> classes=enabled?Bytecode.scan(inputs,bool(cfg,"include_dependencies",false)):Collections.emptyMap();
            Plan plan=plan(cfg,classes);
            plan.warnings.forEach(warning->System.err.println("[WARN] "+warning));
            System.out.printf("Scanned %d classes; Spring Annotation: %d classes; Customize Enhance: %d classes; selected methods: %d%n",
                classes.size(),plan.spring.size(),plan.custom.size(),plan.methods);
            plan.spring.forEach(c->classes.get(c).methods.stream().filter(Bytecode.Method::springPublic)
                .map(Bytecode.Method::signature).distinct().sorted()
                .forEach(m->System.out.println("spring-annotation "+c+"#"+m)));
            plan.custom.forEach((c,s)->s.methods.keySet().forEach(m->System.out.println("customize-enhance "+c+"#"+m)));
            if(!dry) {
                Path destination=output.toAbsolutePath().normalize();
                write(plan,destination);
                System.out.println("Generated: "+destination+" (customize_enhance.xml, agent.properties, plugins.list)");
            } else {
                System.out.println("Dry run: no generated files written.");
            }
        } catch(Exception ex) {
            System.err.println("Enhance generator: "+ex.getMessage());
            usage(); System.exit(1);
        }
    }
    private static void usage() {
        System.err.println("Usage: generate-enhance.sh --jar APP.jar [--jar OTHER.jar | --classes DIR] --config RULES.yml [--output DIR] [--dry-run]");
    }
    static Plan plan(Map<?,?> cfg,Map<String,Bytecode.Clazz> classes) {
        Plan plan=new Plan();
        if(!bool(cfg,"enabled",false)) return plan;
        String defaultMode=mode(str(cfg,"mode",AUTO));
        boolean capture=bool(cfg,"capture_values",false);
        Map<String,Selection> selected=new TreeMap<>();
        int ruleIndex=0;
        for(Object item:list(cfg.get("rules"))) {
            ruleIndex++;
            Map<?,?> rule=map(item);
            keys(rule,"mode","packages","classes","methods","exclude","tags","operation_name");
            String mode=mode(str(rule,"mode",defaultMode));
            List<String> packages=strings(rule.get("packages")), names=strings(rule.get("classes")), methods=strings(rule.get("methods"));
            Map<?,?> excludes=rule.containsKey("exclude")?map(rule.get("exclude")):Collections.emptyMap();
            keys(excludes,"packages","classes","methods");
            List<String> ep=strings(excludes.get("packages")),ec=strings(excludes.get("classes")),em=strings(excludes.get("methods"));
            List<MethodPattern> includes=methodPatterns(methods), excludesMethods=methodPatterns(em);
            Set<String> unmatched=new LinkedHashSet<>(methods);
            if(packages.isEmpty()&&names.stream().noneMatch(n->n.contains(".")&&!n.startsWith("*")&&!n.contains("?")))
                throw new IllegalArgumentException("Rule requires a package or qualified class");
            for(String p:packages) if(!p.matches("[A-Za-z_$][\\w$]*(\\.[A-Za-z_$][\\w$]*)+"))
                throw new IllegalArgumentException("Use a concrete package prefix: "+p);
            Map<String,String> tags=new TreeMap<>();
            if(rule.containsKey("tags")) {
                for(Map.Entry<?,?> tag:map(rule.get("tags")).entrySet())
                    tags.put(string(tag.getKey()),string(tag.getValue()));
            }
            String operation=str(rule,"operation_name","");
            if(!operation.isEmpty() && (!operation.matches("[A-Za-z0-9_./:$#-]{1,150}")))
                throw new IllegalArgumentException("operation_name must be static and at most 150 characters");
            boolean precise=!methods.isEmpty()||!em.isEmpty()||!tags.isEmpty()||!operation.isEmpty();
            if(SPRING.equals(mode)&&precise) throw new IllegalArgumentException("Spring Annotation cannot express method-level rules");
            int matches=0;
            for(Bytecode.Clazz c:classes.values()) {
                if(c.excluded()||!packageMatches(packages,c.name)||!classMatches(names,c.name)
                    ||(!ep.isEmpty()&&packageMatches(ep,c.name))||(!ec.isEmpty()&&classMatches(ec,c.name))) continue;
                for(Bytecode.Method m:c.methods) {
                    if(!m.eligible()) continue;
                    boolean included=methods.isEmpty();
                    for(MethodPattern pattern:includes) {
                        if(pattern.matches(m)) {
                            included=true;
                            // Count all matching includes, even overlapping patterns.
                            unmatched.remove(pattern.source);
                        }
                    }
                    if(!included||excludesMethods.stream().anyMatch(pattern->pattern.matches(m))) continue;
                    Selection s=selected.computeIfAbsent(c.name,k->new Selection(c));
                    s.custom|=CUSTOM.equals(mode)||precise;
                    s.spring|=SPRING.equals(mode);
                    if(!tags.isEmpty()) validateTags(capture,tags,m);
                    Entry existing=s.methods.get(m.signature());
                    if(existing!=null) {
                        Map<String,String> merged=new TreeMap<>(existing.tags);
                        for(Map.Entry<String,String> tag:tags.entrySet()) {
                            String prior=merged.putIfAbsent(tag.getKey(),tag.getValue());
                            if(prior!=null&&!prior.equals(tag.getValue())) throw new IllegalArgumentException("Conflicting tag for "+c.name+"#"+m.signature());
                        }
                        if(!operation.isEmpty()&&!existing.operation.isEmpty()&&!operation.equals(existing.operation))
                            throw new IllegalArgumentException("Conflicting operation_name for "+c.name+"#"+m.signature());
                        s.methods.put(m.signature(),new Entry(m,merged,operation.isEmpty()?existing.operation:operation));
                    } else s.methods.put(m.signature(),new Entry(m,tags,operation));
                    matches++;
                }
            }
            if(matches==0) throw new IllegalArgumentException("Rule "+ruleIndex+" matched no eligible methods: "+names+" "+packages+" "+methods);
            for(String pattern:unmatched)
                plan.warnings.add("Rule "+ruleIndex+": no eligible method matched '"+pattern+"' in classes="+names+", packages="+packages);
            if((!tags.isEmpty()||!operation.isEmpty())&&matches!=1)
                throw new IllegalArgumentException("Tags/operation_name require exactly one matched method; specify its signature");
        }
        if(selected.isEmpty()) throw new IllegalArgumentException("Enabled configuration has no matching rules");
        for(Selection s:selected.values()) {
            // Spring's actual 9.6.0 matcher is public declared instance methods.
            // Prefer Customize if Spring would miss a requested method or enhance an excluded one.
            boolean compatible=s.clazz.spring()&&s.clazz.methods.stream().allMatch(m->
                m.springPublic()==s.methods.containsKey(m.signature()));
            if(s.spring&&(s.custom||!compatible)) throw new IllegalArgumentException("Spring Annotation cannot safely cover "+s.clazz.name);
            if(compatible&&!s.custom) plan.spring.add(s.clazz.name); else plan.custom.put(s.clazz.name,s);
            plan.methods+=s.methods.size();
        }
        if(selected.size()>integer(cfg,"max_classes",200)||plan.methods>integer(cfg,"max_methods",1000))
            throw new IllegalArgumentException("Rule count exceeds max_classes/max_methods; narrow the selection");
        return plan;
    }
    private static final class MethodPattern {
        final String source;
        final String name;
        final List<String> types; // null means all overloads; empty means zero parameters.

        MethodPattern(String source,String name,List<String> types) {
            this.source=source; this.name=name; this.types=types;
        }

        boolean matches(Bytecode.Method method) {
            if(!glob(name,method.name)) return false;
            if(types==null) return true;
            Type[] actual=Type.getArgumentTypes(method.desc);
            if(types.size()!=actual.length) return false;
            for(int i=0;i<actual.length;i++) if(!typeMatches(types.get(i),actual[i])) return false;
            return true;
        }
    }

    private static List<MethodPattern> methodPatterns(List<String> patterns) {
        List<MethodPattern> parsed=new ArrayList<>();
        for(String pattern:patterns) parsed.add(parseMethodPattern(pattern));
        return parsed;
    }

    private static MethodPattern parseMethodPattern(String pattern) {
        int open=pattern.indexOf('('), close=pattern.indexOf(')');
        if(open<0) {
            if(close<0 && pattern.indexOf(',')<0) return new MethodPattern(pattern,pattern,null);
            throw invalidSignature(pattern);
        }
        if(open==0 || close!=pattern.length()-1 || pattern.indexOf('(',open+1)>=0)
            throw invalidSignature(pattern);
        String name=pattern.substring(0,open).trim();
        if(name.isEmpty()||name.indexOf(',')>=0) throw invalidSignature(pattern);
        String inner=pattern.substring(open+1,close).trim();
        List<String> types=new ArrayList<>();
        if(inner.isEmpty()) return new MethodPattern(pattern,name,types);

        // Keep only the erased parameter types. Commas in nested generics
        // are not argument separators; no generic type resolution is needed.
        StringBuilder type=new StringBuilder();
        int depth=0;
        char previous=0;
        for(char ch:inner.toCharArray()) {
            if(ch=='<') {
                if(previous==0||previous=='<'||previous==','||previous=='>'||previous=='['||previous==']')
                    throw invalidSignature(pattern);
                depth++;
            } else if(ch=='>') {
                if(depth==0||previous=='<'||previous==',') throw invalidSignature(pattern);
                depth--;
            } else if(ch==',' && depth==0) {
                types.add(normalizeType(type.toString(),false,pattern));
                type.setLength(0);
            } else if(ch==',' && (previous=='<'||previous==',')) {
                throw invalidSignature(pattern);
            } else if(depth==0) {
                type.append(ch);
            }
            if(!Character.isWhitespace(ch)) previous=ch;
        }
        if(depth!=0) throw invalidSignature(pattern);
        types.add(normalizeType(type.toString(),true,pattern));
        return new MethodPattern(pattern,name,types);
    }

    private static String normalizeType(String value,boolean last,String pattern) {
        String type=value.trim().replaceAll("\\s*\\[\\s*\\]","[]");
        if(type.endsWith("...")) {
            if(!last) throw invalidSignature(pattern);
            String element=type.substring(0,type.length()-3).trim();
            if(element.isEmpty()) throw invalidSignature(pattern);
            type=element+"[]";
        }
        if(type.isEmpty()||type.contains("...")||type.chars().anyMatch(Character::isWhitespace))
            throw invalidSignature(pattern);
        return type;
    }

    private static IllegalArgumentException invalidSignature(String pattern) {
        return new IllegalArgumentException("Invalid method signature: "+pattern);
    }

    static boolean methodMatches(List<String> patterns,Bytecode.Method method) {
        return methodPatterns(patterns).stream().anyMatch(pattern->pattern.matches(method));
    }
    static boolean typeMatches(String pattern,Type actual) {
        String name=actual.getClassName();
        if(pattern.equals("string")) pattern="java.lang.String";
        if(pattern.endsWith(".class")) pattern=pattern.substring(0,pattern.length()-6);
        if(pattern.equals(name)||pattern.equals(Bytecode.official(actual))) return true;
        if(actual.getSort()==Type.ARRAY) {
            if(!pattern.endsWith("[]")) return false;
            return typeMatches(pattern.substring(0,pattern.length()-2),Type.getType(actual.getDescriptor().substring(1)));
        }
        return actual.getSort()==Type.OBJECT && !pattern.contains(".") && name.substring(name.lastIndexOf('.')+1).equals(pattern);
    }
    private static final Set<String> SCALAR_TAG_TYPES=new HashSet<>(Arrays.asList(
        "java.lang.Boolean","java.lang.Byte","java.lang.Character","java.lang.Short",
        "java.lang.Integer","java.lang.Long","java.lang.Float","java.lang.Double","java.lang.String"));

    private static void validateTags(boolean capture,Map<String,String> tags,Bytecode.Method method) {
        if(!capture) throw new IllegalArgumentException("Tags require explicit capture_values: true");
        Type[] args=Type.getArgumentTypes(method.desc);
        for(Map.Entry<String,String> tag:tags.entrySet()) {
            String key=tag.getKey(),expr=tag.getValue();
            if(!key.matches("[A-Za-z][A-Za-z0-9_.-]{0,63}")||
                key.toLowerCase(Locale.ROOT).matches(".*(pass|secret|token|auth|cookie|phone|email|mobile|card|identity|credential|user.?id|address|session|otp).*"))
                throw new IllegalArgumentException("Sensitive or invalid tag key: "+key);
            Type type;
            if(expr.equals("returnedObj")) type=Type.getReturnType(method.desc);
            else if(expr.matches("arg\\[(0|[1-9][0-9]*)\\]")) {
                int index=Integer.parseInt(expr.substring(4,expr.length()-1));
                if(index>=args.length) throw new IllegalArgumentException("Tag argument index out of range");
                type=args[index];
            } else throw new IllegalArgumentException("Only direct arg[n] or returnedObj is allowed; no getters, fields or containers");
            // Only direct scalar values; never evaluate getters, fields or containers.
            int sort=type.getSort();
            if(!(sort>=Type.BOOLEAN&&sort<=Type.DOUBLE)
                && !(sort==Type.OBJECT&&SCALAR_TAG_TYPES.contains(type.getClassName())))
                throw new IllegalArgumentException("Tag must reference a primitive, boxed primitive or String: "+key);
        }
    }
    static void write(Plan plan,Path out) throws Exception {
        Files.createDirectories(out);
        Path xml=out.resolve("customize_enhance.xml");
        StringWriter buffer=new StringWriter();
        XMLStreamWriter w=XMLOutputFactory.newFactory().createXMLStreamWriter(buffer);
        w.writeStartDocument("UTF-8","1.0"); w.writeCharacters("\n"); w.writeStartElement("enhanced");
        for(Map.Entry<String,Selection> c:plan.custom.entrySet()) {
            w.writeCharacters("\n  "); w.writeStartElement("class"); w.writeAttribute("class_name",c.getKey());
            for(Entry e:c.getValue().methods.values()) {
                w.writeCharacters("\n    "); w.writeStartElement("method");
                w.writeAttribute("method",e.method.signature()); w.writeAttribute("static",String.valueOf(e.method.statik()));
                if(!e.operation.isEmpty()) w.writeAttribute("operation_name",e.operation);
                for(Map.Entry<String,String> tag:e.tags.entrySet()) {
                    w.writeStartElement("tag");w.writeAttribute("key",tag.getKey());w.writeCharacters(tag.getValue());w.writeEndElement();
                }
                w.writeEndElement();
            }
            w.writeCharacters("\n  "); w.writeEndElement();
        }
        w.writeCharacters("\n"); w.writeEndElement(); w.writeEndDocument(); w.close();
        StringBuilder props=new StringBuilder(),plugins=new StringBuilder();
        if(!plan.spring.isEmpty()) {
            StringJoiner regex=new StringJoiner("|","^(?:",")$");
            plan.spring.forEach(c->regex.add(Pattern.quote(c)));
            props.append("plugin.springannotation.classname_match_regex=").append(escapeProperty(regex.toString())).append('\n');
            plugins.append("apm-spring-annotation-plugin\n");
        }
        if(!plan.custom.isEmpty()) {
            props.append("plugin.customize.enhance_file=").append(escapeProperty(xml.toString())).append('\n');
            plugins.append("apm-customize-enhance-plugin\n");
        }
        atomic(xml,buffer.toString()+"\n");
        atomic(out.resolve("agent.properties"),props.toString());
        atomic(out.resolve("plugins.list"),plugins.toString());
    }
    private static String escapeProperty(String s) { return s.replace("\\","\\\\"); }
    private static void atomic(Path dest,String data) throws IOException {
        Path temp=Files.createTempFile(dest.getParent(),".enhance-",".tmp");
        try {
            Files.write(temp,data.getBytes(StandardCharsets.UTF_8));
            try { Files.move(temp,dest,StandardCopyOption.ATOMIC_MOVE,StandardCopyOption.REPLACE_EXISTING); }
            catch(AtomicMoveNotSupportedException e) { Files.move(temp,dest,StandardCopyOption.REPLACE_EXISTING); }
        } finally { Files.deleteIfExists(temp); }
    }
    private static boolean glob(String pattern,String value) {
        StringBuilder regex=new StringBuilder("^");
        for(char ch:pattern.toCharArray()) regex.append(ch=='*'?".*":ch=='?'?".":Pattern.quote(String.valueOf(ch)));
        return value.matches(regex.append('$').toString());
    }
    private static boolean packageMatches(List<String> ps,String name) {
        return ps.isEmpty()||ps.stream().anyMatch(p->name.startsWith(p+"."));
    }
    private static boolean classMatches(List<String> ps,String name) {
        return ps.isEmpty()||ps.stream().anyMatch(p->glob(p,p.contains(".")?name:name.substring(name.lastIndexOf('.')+1)));
    }
    private static String mode(String s) {
        if(!Arrays.asList(AUTO,SPRING,CUSTOM).contains(s)) throw new IllegalArgumentException("Invalid mode: "+s);
        return s;
    }
    private static Map<?,?> map(Object o) {
        if(!(o instanceof Map)) throw new IllegalArgumentException("Expected YAML mapping");
        return (Map<?,?>)o;
    }
    private static void keys(Map<?,?> m,String... allowed) {
        for(Object k:m.keySet()) if(!Arrays.asList(allowed).contains(k)) throw new IllegalArgumentException("Unknown configuration key: "+k);
    }
    private static List<?> list(Object o) {
        if(o==null) return Collections.emptyList();
        return o instanceof List?(List<?>)o:Collections.singletonList(o);
    }
    private static List<String> strings(Object o) {
        List<String> result=new ArrayList<>();
        for(Object item:list(o)) result.add(string(item));
        return result;
    }
    private static String string(Object o) {
        if(!(o instanceof String)||((String)o).trim().isEmpty()) throw new IllegalArgumentException("Expected nonempty string");
        return ((String)o).trim();
    }
    private static String str(Map<?,?> m,String k,String fallback) { return m.containsKey(k)?string(m.get(k)):fallback; }
    private static boolean bool(Map<?,?> m,String k,boolean fallback) {
        if(!m.containsKey(k)) return fallback;
        if(!(m.get(k) instanceof Boolean)) throw new IllegalArgumentException(k+" must be true or false");
        return (Boolean)m.get(k);
    }
    private static int integer(Map<?,?> m,String k,int fallback) {
        if(!m.containsKey(k)) return fallback;
        Object n=m.get(k);
        if(!(n instanceof Integer)||(Integer)n<1) throw new IllegalArgumentException(k+" must be a positive integer");
        return (Integer)n;
    }
}
