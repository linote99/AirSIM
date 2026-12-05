package com.airsim.remote;

import android.graphics.Color;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

/** Contact grouping and avatar colors, ported from the web phone
 *  (phone.html): pinyin group key by surname, avatar color by hash. */
public final class ContactUtil {
    private static final Map<String, String> PINYIN = new LinkedHashMap<>();
    private static final int[] AV_COLORS = {
            Color.parseColor("#7bc47f"), Color.parseColor("#4a90d9"),
            Color.parseColor("#f5a623"), Color.parseColor("#9b7bd4"),
            Color.parseColor("#e0655a"), Color.parseColor("#3db7a4"),
    };

    static {
        PINYIN.put("A", "阿安爱艾");
        PINYIN.put("B", "白包宝保鲍毕卞柏班贝卜巴");
        PINYIN.put("C", "蔡曹岑常昌车陈程成池迟崔");
        PINYIN.put("D", "戴邓狄刁丁董杜段");
        PINYIN.put("E", "鄂");
        PINYIN.put("F", "范方房费冯封符傅樊");
        PINYIN.put("G", "甘高葛耿龚古顾关郭盖");
        PINYIN.put("H", "韩何贺洪侯胡花华黄郝霍");
        PINYIN.put("J", "纪季贾江姜蒋焦金靳晋");
        PINYIN.put("K", "康柯孔寇");
        PINYIN.put("L", "赖兰蓝郎乐雷黎李连梁廖林刘柳龙楼卢鲁陆罗吕");
        PINYIN.put("M", "马麦满毛梅孟米苗莫牟穆");
        PINYIN.put("N", "倪聂牛宁");
        PINYIN.put("O", "欧");
        PINYIN.put("P", "潘庞裴彭皮朴蒲");
        PINYIN.put("Q", "齐祁戚钱强秦邱屈");
        PINYIN.put("R", "任荣阮");
        PINYIN.put("S", "单商邵佘申沈盛石史舒苏孙宋");
        PINYIN.put("T", "谭唐陶滕田佟童涂");
        PINYIN.put("W", "万汪王危韦魏温翁吴武伍");
        PINYIN.put("X", "夏向肖谢辛邢徐许薛");
        PINYIN.put("Y", "严言阎杨姚叶易殷尹应尤游于余俞虞喻袁岳云");
        PINYIN.put("Z", "翟詹张章赵郑钟周朱诸祝庄宗邹祖左曾查");
    }

    private ContactUtil() {}

    /** Group key: A–Z by first letter or surname pinyin, "#" otherwise. */
    public static String groupKey(String name) {
        if (name == null || name.isEmpty()) return "#";
        String first = name.substring(0, 1).toUpperCase();
        if (first.compareTo("A") >= 0 && first.compareTo("Z") <= 0) return first;
        for (Map.Entry<String, String> entry : PINYIN.entrySet()) {
            if (entry.getValue().contains(first)) return entry.getKey();
        }
        return "#";
    }

    /** Avatar background color, stable per name. */
    public static int avColor(String name) {
        if (name == null) name = "";
        int sum = 0;
        for (int index = 0; index < name.length(); index++) sum += name.charAt(index);
        return AV_COLORS[sum % AV_COLORS.length];
    }

    /** Sorts contacts by group key, then by name (web-phone order). */
    public static List<JSONObject> sort(List<JSONObject> contacts) {
        List<JSONObject> sorted = new ArrayList<>(contacts);
        sorted.sort(Comparator.comparing(
                        (JSONObject contact) -> groupKey(contact.optString("name", "")))
                .thenComparing(contact -> contact.optString("name", "")));
        return sorted;
    }

    public static List<String> numbers(JSONObject contact) {
        List<String> result = new ArrayList<>();
        JSONArray array = contact.optJSONArray("numbers");
        if (array == null) return result;
        for (int index = 0; index < array.length(); index++) {
            String number = array.optString(index, "");
            if (!number.isEmpty()) result.add(number);
        }
        return result;
    }
}
