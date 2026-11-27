package com.zwbd.agentnexus.sdui.agent;

import java.util.List;
import java.util.Map;

/** Minimal validator for the bounded schemas emitted by AgentMcpController. */
public final class AgentInputValidator {
    private AgentInputValidator() { }
    public static void validate(Object value, Map<?, ?> schema, String path) {
        var problems = new java.util.ArrayList<String>();
        collect(value, schema, path, problems);
        if (!problems.isEmpty()) throw error(String.join("；", problems));
    }
    private static void collect(Object value, Map<?, ?> schema, String path, List<String> problems) {
        try { validateNode(value, schema, path, problems); }
        catch (IllegalArgumentException e) { problems.add(e.getMessage()); }
    }
    private static void validateNode(Object value, Map<?, ?> schema, String path, List<String> problems) {
        Object type=schema.get("type");
        if ("object".equals(type)) {
            if (!(value instanceof Map<?, ?> map)) throw error(path+" 必须为对象");
            Map<?, ?> properties=schema.get("properties") instanceof Map<?, ?> p?p:Map.of();
            if(schema.get("required") instanceof List<?> required) for(Object key:required)
                if(!map.containsKey(key)) problems.add(path+" 缺少必填参数 "+key);
            for(var entry:map.entrySet()) {
                if(!properties.containsKey(entry.getKey())) {
                    if(Boolean.FALSE.equals(schema.get("additionalProperties"))) problems.add(path+" 未知参数 "+entry.getKey());
                } else collect(entry.getValue(),(Map<?,?>)properties.get(entry.getKey()),path+"."+entry.getKey(),problems);
            }
        } else if("array".equals(type)) {
            if(!(value instanceof List<?> list)) throw error(path+" 必须为数组");
            bound(list.size(),schema,"minItems","maxItems",path);
            if(schema.get("items") instanceof Map<?,?> item)for(int i=0;i<list.size();i++)collect(list.get(i),item,path+"["+i+"]",problems);
        } else if("string".equals(type)) {
            if(!(value instanceof String s))throw error(path+" 必须为字符串");
            bound(s.codePointCount(0,s.length()),schema,"minLength","maxLength",path);
            if (schema.get("pattern") instanceof String pattern && !java.util.regex.Pattern.compile(pattern).matcher(s).find())
                throw error(path+" 不符合格式要求");
        } else if("integer".equals(type)) {
            if (!(value instanceof Number)) throw error(path+" 必须为整数");
            final java.math.BigDecimal number;
            try {
                number = new java.math.BigDecimal(value.toString());
                number.longValueExact();
            } catch (ArithmeticException | NumberFormatException e) { throw error(path+" 必须为64位整数"); }
            if (schema.get("minimum") instanceof Number min && number.compareTo(new java.math.BigDecimal(min.toString())) < 0)
                throw error(path+" 低于最小值 "+min);
            if (schema.get("maximum") instanceof Number max && number.compareTo(new java.math.BigDecimal(max.toString())) > 0)
                throw error(path+" 超过最大值 "+max);
        } else if("number".equals(type)) {
            if (!(value instanceof Number number) || !Double.isFinite(number.doubleValue())) throw error(path+" 必须为有限数值");
            if (schema.get("minimum") instanceof Number min && number.doubleValue() < min.doubleValue()) throw error(path+" 低于最小值 "+min);
            if (schema.get("maximum") instanceof Number max && number.doubleValue() > max.doubleValue()) throw error(path+" 超过最大值 "+max);
        } else if("boolean".equals(type) && !(value instanceof Boolean)) throw error(path+" 必须为 boolean");
        if(schema.get("enum") instanceof List<?> allowed && !allowed.contains(value))throw error(path+" 不是允许的值");
    }
    private static void bound(int value,Map<?,?> schema,String low,String high,String path){
        if(schema.get(low) instanceof Number n && value<n.doubleValue())throw error(path+" 低于最小值 "+n);
        if(schema.get(high) instanceof Number n && value>n.doubleValue())throw error(path+" 超过最大值 "+n);
    }
    private static IllegalArgumentException error(String message){return new IllegalArgumentException(message);}
}
