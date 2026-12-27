package chat.api.manyi.com.core.auth

/**
 * 二维码渲染脚本（供本地登录页内联使用）
 *
 * 计算在 [QrEncoder] 里用 Kotlin 完成（能做单元测试），
 * 这里只负责把布尔矩阵画到 canvas 上。
 *
 * ## 为什么不在页面里算
 *
 * 上一版把整个编码算法塞进 HTML 字符串，出了问题只能靠肉眼看
 * 「黑白格子长得像不像」——而缺了格式信息和掩码的二维码，
 * 肉眼**看起来完全正常**，就是扫不出来。这种缺陷在字符串里根本没法验。
 *
 * 拆开之后：矩阵由 Kotlin 生成，可以用测试逐位核对；
 * JS 只做 `fillRect`，没有算法，也就没有出错空间。
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
object QrJavascript {

    /**
     * 生成一段可直接内联进 `<script>` 的代码。
     *
     * 它会往 `#qrBox` 里追加一个 canvas。
     *
     * @param content 二维码内容
     * @return 内容过长无法编码时返回空串
     */
    fun build(content: String): String {
        val matrix = QrEncoder.encode(content) ?: return ""
        val compact = QrEncoder.toCompact(matrix)
        val quoted = org.json.JSONObject.quote(compact)

        return """
        (function(){
          var rows=$quoted.split('\n');
          var n=rows.length;
          var box=document.getElementById('qrBox');
          if(!box||n===0)return;

          // 每格至少 3px，外加 4 格静区，保证扫码器能定位
          var quiet=4;
          var scale=Math.max(3,Math.floor(280/(n+quiet*2)));
          var side=(n+quiet*2)*scale;

          var canvas=document.createElement('canvas');
          canvas.width=side;canvas.height=side;
          var ctx=canvas.getContext('2d');
          ctx.fillStyle='#fff';ctx.fillRect(0,0,side,side);
          ctx.fillStyle='#000';
          for(var y=0;y<n;y++){
            var row=rows[y];
            for(var x=0;x<n;x++){
              if(row.charCodeAt(x)===49){ /* '1' */
                ctx.fillRect((x+quiet)*scale,(y+quiet)*scale,scale,scale);
              }
            }
          }
          box.appendChild(canvas);
        })();
        """.trimIndent()
    }

    /** 是否可编码（内容不过长） */
    fun canEncode(content: String): Boolean = QrEncoder.encode(content) != null
}
