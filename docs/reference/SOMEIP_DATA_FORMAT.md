# SOME/IP 数据格式规范

> 来源：`c11carcontrol202008` XmlUtils.smali 逆向
> 这是**解析 SOME/IP payload 的关键规则**，之前完全缺失。

---

## 一、数据长度规则

```java
// SomeIpService$Callback.smali L~12261
if (message.length != 4 && message.length != 8) {
    Log.d(TAG, "onMessage eventId: " + eventId
               + " not 4 or 8 message.length " + message.length);
    return;   // ★ 只处理 4 或 8 字节的 payload
}
```

**规则：SOME/IP payload 只有两种合法长度 —— 4 字节或 8 字节。**

| 长度 | 类型 | 转换方法 |
|---|---|---|
| **4 字节** | int32 | `XmlUtils.bytesToint(byte[])` |
| **8 字节** | double | `XmlUtils.byteArrayToDouble(byte[])` |

---

## 二、4 字节 → int 解析（完整实现）

```java
public static int bytesToint(byte[] p) {
    return ((p[3] & 0xff) << 24)
         | ((p[2] & 0xff) << 16)
         | ((p[1] & 0xff) << 8)
         |  (p[0] & 0xff);
}
```

**字节序**：`p[3]` 是最高字节，`p[0]` 是最低字节。

用 C 表示：
```c
int32_t parse_int32(const uint8_t *p) {
    return ((int32_t)p[3] << 24) | ((int32_t)p[2] << 16)
         | ((int32_t)p[1] <<  8) |  (int32_t)p[0];
}
```

---

## 三、8 字节 → double 解析

```java
public static double byteArrayToDouble(byte[] p) {
    // 逐字节拼成 long
    long v = 0;
    v |= ((long)(p[7] & 0xff)) << 56;
    v |= ((long)(p[6] & 0xff)) << 48;
    v |= ((long)(p[5] & 0xff)) << 40;
    v |= ((long)(p[4] & 0xff)) << 32;
    v |= ((long)(p[3] & 0xff)) << 24;
    v |= ((long)(p[2] & 0xff)) << 16;
    v |= ((long)(p[1] & 0xff)) <<  8;
    v |= ((long)(p[0] & 0xff));
    return Double.longBitsToDouble(v);
}
```

**字节序**：`p[7]` 最高位，`p[0]` 最低位。

用 C 表示：
```c
double parse_double(const uint8_t *p) {
    uint64_t v = ((uint64_t)p[7] << 56) | ((uint64_t)p[6] << 48)
               | ((uint64_t)p[5] << 40) | ((uint64_t)p[4] << 32)
               | ((uint64_t)p[3] << 24) | ((uint64_t)p[2] << 16)
               | ((uint64_t)p[1] <<  8) |  (uint64_t)p[0];
    double d; memcpy(&d, &v, 8); return d;
}
```

---

## 四、double → 8 字节（反向，用于发布）

`XmlUtils.doubletobyte(double)` 是逆操作，用于**发布**数值型信号。

发布浮点信号时，payload 必须按同样规则编码成 8 字节。

---

## 五、显示格式化

```java
new DecimalFormat("##0.0")   // 1 位小数
```

示例：节气门开度 `OPCODE_VCU_THROTTLEPOSITION`：
```java
if (eventId == OPCODE_VCU_THROTTLEPOSITION) {
    if (message.length == 8) {
        double v = byteArrayToDouble(message);
        String s = new DecimalFormat("##0.0").format(v);   // "12.5"
    } else {
        Log.d("onMessage message.length!=8");
    }
}
```

---

## 六、其他工具方法

`XmlUtils` 里还有：

| 方法 | 用途 |
|---|---|
| `byteArrayToHexStr(byte[])` | 转十六进制字符串（调试）|
| `bytesToint(byte[])` | 4 字节 → int |
| `byteArrayToDouble(byte[])` | 8 字节 → double |
| `doubletobyte(double)` | double → 8 字节 |
| `ReadXml(String, Context)` | 读 XML 配置 |
| `getNodeValue(...)` | 取 XML 节点值 |
| `saveXml(...)` | 保存 XML |

---

## 七、对我们底座的意义

### 现状
我们的 `c11someip` 现在把 payload 当 **ASCII 字符串**输出：
```
12:34:56.789 svc=36931 evt=45102 len=4 val="..."
```

**如果 4/8 字节但非 ASCII**（如节气门 12.5 的 double），现在的代码会输出 `hex=`。

### 需要改进
在 `c11someip.c` 的 `cb_onMessage` 里增加数值解析：

```c
if (len == 4) {
    int32_t v = ((int32_t)b[3] << 24) | ((int32_t)b[2] << 16)
              | ((int32_t)b[1] <<  8) |  (int32_t)b[0];
    fprintf(out, " int=%d", v);
} else if (len == 8) {
    uint64_t u = ...;  double d;  memcpy(&d, &u, 8);
    fprintf(out, " dbl=%.2f", d);
}
```

这样第三方拿到的就是**解析后的物理量**，不是原始字节。

---

## 八、待验证

1. **字节序确认**：上面的推导基于 smali 反编译。
   需要上机实测验证（发一个已知值，看返回）。
2. **是否有缩放系数**：某些信号可能 raw 值 × 系数 = 物理量。
   `DecimalFormat` 只做显示格式化，不一定等于物理单位。
3. **4 字节 int 的有符号性**：Java 的 `int` 是有符号的，
   C 实现也要用 `int32_t`。
