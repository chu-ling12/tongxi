package cn.tongxi;

import com.fasterxml.jackson.core.type.TypeReference;
import com.fasterxml.jackson.databind.ObjectMapper;
import java.util.*;

/** JSON helpers preserve the original snake_case API contract. */
final class Json {
    static final ObjectMapper MAPPER = new ObjectMapper();
    static Map<String,Object> obj(Object... pairs) {
        Map<String,Object> out = new LinkedHashMap<>();
        for (int i=0;i<pairs.length;i+=2) out.put((String)pairs[i], pairs[i+1]);
        return out;
    }
    @SuppressWarnings("unchecked") static Map<String,Object> map(Object value) { return (Map<String,Object>)value; }
    @SuppressWarnings("unchecked") static <T> List<T> list(Object value) { return value == null ? List.of() : (List<T>)value; }
    static String str(Map<String,Object> map, String key) { return Objects.toString(map.get(key), ""); }
    static int integer(Map<String,Object> map, String key) { return ((Number)map.getOrDefault(key, 0)).intValue(); }
    static boolean flag(Map<String,Object> map, String key) { return Boolean.TRUE.equals(map.get(key)); }
    static double number(Map<String,Object> map, String key) { return ((Number)map.getOrDefault(key, 0)).doubleValue(); }
    static int chars(String text) { return text.codePointCount(0, text.length()); }
    static String cut(String text, int count) { return text.substring(0, text.offsetByCodePoints(0, Math.min(count, chars(text)))); }
    static double round(double n, int scale) { return java.math.BigDecimal.valueOf(n).setScale(scale, java.math.RoundingMode.HALF_EVEN).doubleValue(); }
    static String write(Object value) {
        try { return MAPPER.writeValueAsString(value); } catch(Exception e) { throw new IllegalStateException(e); }
    }
    static Map<String,Object> read(String text) {
        try { return MAPPER.readValue(text, new TypeReference<>(){}); } catch(Exception e) { throw new IllegalArgumentException("JSON格式错误",e); }
    }
}
