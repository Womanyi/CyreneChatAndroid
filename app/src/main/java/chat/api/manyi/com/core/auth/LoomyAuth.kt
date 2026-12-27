package chat.api.manyi.com.core.auth

/**
 * 讯飞 Loomy 登录
 *
 * 整条流程放在**应用自托管的网页**里：微信扫码 →（必要时）绑手机 → 完成。
 *
 * ## 之前"扫码后无反应"的真正原因
 *
 * 三层叠加，缺一不可：
 *
 * ① **uuid 被反复重抓**
 *    微信每次返回授权页都带一个**新的 uuid**，而 uuid 是"这一个二维码"的
 *    身份。旧代码渲染页面时抓一次（uuid A），`poll()` 每次进来又抓一次
 *    （uuid B）—— 用户扫了 A，应用却在问 B，于是永远等不到结果。
 *
 * ② **bind 分支抛异常，界面没接**
 *    扫码成功后 `bindAuth` 会返回 `needBind`：该微信还没绑手机号时必须先绑。
 *    旧代码直接 `throw NeedsBindPhone`，而登录面板只把 `ChannelException`
 *    显示成红字 —— 这个不是 ChannelException，就被当成"没反应"。
 *
 * ③ **二维码图片地址失效时返回 HTML**
 *    `/connect/qrcode/{uuid}` 只在 uuid 有效时给图；失效时回
 *    `text/html; charset=gbk` 的错误页，浏览器里就是一段乱码。
 *
 * ## 现在的做法
 *
 *   · uuid 抓到就**锁住**，绝不重抓
 *   · 绑手机在同一个页面里完成（短信验证码），不再依赖原生面板
 *   · 图片加载失败时用 `onerror` 换成文字提示，不留乱码
 *
 * @author ManYi（LuLu） · womanyi2023@outlook.com
 */
class LoomyAuth(@Suppress("unused") private val appVersion: String) : LoginSession {

    private companion object {
        const val TAG = "LoomyAuth"

        /** 讯飞 Loomy 的微信 appid（OFM LOOMY_WECHAT_APP_ID） */
        const val WECHAT_APP_ID = "wx18d60be432287cf8"
        const val WECHAT_REDIRECT = "https://loomy.xunfei.cn/oauth/wechat/callback"

        const val WECHAT_UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Safari/537.36"

        /** 长轮询超时，微信侧会挂 25 秒左右 */
        const val POLL_READ_TIMEOUT = 40_000
    }

    private val state: String = UUIDCompat.randomHex(16)
    private val pageServer = LoopbackPageServer()

    @Volatile private var uuid: String = ""
    @Volatile private var lastErrcode: String = ""
    @Volatile private var pagePort: Int = 0

    /** 需要绑手机时，把 rcode 留在这里等页面提交短信 */
    @Volatile private var pendingRcode: String = ""

    /** 扫码/绑定结果，poll() 取走 */
    @Volatile private var finished: LoginResult? = null

    @Volatile private var lastError: String = ""

    /** 微信授权页（仅用于抓 uuid） */
    private val wxAuthUrl: String
        get() = "https://open.weixin.qq.com/connect/qrconnect" +
                "?appid=$WECHAT_APP_ID" +
                "&redirect_uri=${ChannelClient.enc(WECHAT_REDIRECT)}" +
                "&response_type=code&scope=snsapi_login&state=$state#wechat_redirect"

    override val loginUrl: String
        get() {
            if (pagePort == 0) {
                pagePort = pageServer.start { req -> route(req) }
            }
            return "http://127.0.0.1:$pagePort/qr"
        }

    override val instruction: String
        get() = "扫码后用微信确认；若该微信未绑手机号，按页面提示补一次验证码即可"

    override fun close() {
        pageServer.stop()
    }

    // ================= 本地路由 =================

    private fun route(req: LoopbackPageServer.Request): LoopbackPageServer.Response =
        when (req.path) {
            "/qr" -> LoopbackPageServer.Response.html(qrPage())

            // 页面自己轮询扫码状态（浏览器不能跨域，必须走本地）
            "/poll" -> {
                val status = runCatching { pollOnce() }.getOrElse { "pending" }
                LoopbackPageServer.Response.json(
                    org.json.JSONObject().put("status", status).toString()
                )
            }

            // 需要绑手机时：发验证码
            "/bind/send" -> {
                val body = org.json.JSONObject(req.body.ifBlank { "{}" })
                val phone = body.optString("phone")
                val r = runCatching {
                    val msgid = LoomyAccount.bindSendMsg(pendingRcode, phone)
                    pendingMsgId = msgid
                }
                r.fold(
                    onSuccess = { json(ok = true, msg = "验证码已发送") },
                    onFailure = { json(ok = false, msg = it.message ?: "发送失败") },
                )
            }

            // 需要绑手机时：提交验证码完成登录
            "/bind/submit" -> {
                val body = org.json.JSONObject(req.body.ifBlank { "{}" })
                val r = runCatching {
                    LoomyAccount.bindCheckCode(
                        pendingRcode,
                        body.optString("code"),
                        pendingMsgId,
                    )
                }
                r.fold(
                    onSuccess = { login ->
                        finished = login
                        json(ok = true, msg = "登录成功")
                    },
                    onFailure = { json(ok = false, msg = it.message ?: "绑定失败") },
                )
            }

            else -> LoopbackPageServer.Response.html("<html><body>404</body></html>", 404)
        }

    @Volatile private var pendingMsgId: String = ""

    private fun json(ok: Boolean, msg: String): LoopbackPageServer.Response =
        LoopbackPageServer.Response.json(
            org.json.JSONObject().put("ok", ok).put("message", msg).toString()
        )

    // ================= 驱动 =================

    /** 页面轮询：查一次微信扫码状态 */
    private fun pollOnce(): String {
        if (uuid.isBlank() && !tryExtractUuid()) return "pending"

        val query = StringBuilder()
            .append("uuid=").append(ChannelClient.enc(uuid))
        if (lastErrcode.isNotBlank()) {
            query.append("&last=").append(ChannelClient.enc(lastErrcode))
        }
        query.append("&_=").append(System.currentTimeMillis())

        val body = ChannelHttp.getRaw(
            "https://long.open.weixin.qq.com/connect/l/qrconnect?$query",
            mapOf("User-Agent" to WECHAT_UA, "Referer" to wxAuthUrl),
            readTimeoutMs = POLL_READ_TIMEOUT,
        )
        if (body.isBlank()) return "pending"

        val errcode = Regex("wx_errcode\\s*=\\s*(\\d+)").find(body)
            ?.groupValues?.getOrNull(1).orEmpty()
        val code = Regex("wx_code\\s*=\\s*'([^']*)'").find(body)
            ?.groupValues?.getOrNull(1).orEmpty()
        if (errcode.isNotBlank()) lastErrcode = errcode

        return when (errcode) {
            "408" -> "pending"      // 等待扫码
            "404" -> "logging"      // 已扫码，待确认
            "403" -> "canceled"
            "402" -> {
                uuid = ""
                "expired"
            }
            "405" -> {
                if (code.isBlank()) return "pending"
                onWechatCode(code)
            }
            else -> "pending"
        }
    }

    /** 拿到微信 code：换凭据，或转去绑手机 */
    private fun onWechatCode(code: String): String {
        val bind = runCatching { LoomyAccount.bindAuth(code) }
            .getOrElse {
                lastError = it.message ?: "微信授权失败"
                return "error"
            }

        if (bind.needBind) {
            // 该微信还没绑手机：把 rcode 存起来，让页面显示绑定表单
            pendingRcode = bind.rcode
            return "need_phone"
        }

        val login = runCatching { LoomyAccount.bindSkip(bind.rcode) }
            .getOrElse {
                lastError = it.message ?: "换取凭据失败"
                return "error"
            }
        finished = login
        return "success"
    }

    /**
     * 扫码轮询（原生侧）。
     *
     * 页面已经在自己轮询；这里保留是为了兼容旧的调用路径 ——
     * 面板仍然会定时叫它，一旦页面那边成功就立刻返回。
     */
    override fun poll(): LoginResult? {
        finished?.let {
            finished = null
            return it
        }
        if (lastError.isNotBlank()) {
            val e = lastError
            lastError = ""
            throw ChannelException(e)
        }
        return null
    }

    // ================= 页面 =================

    private fun qrPage(): String {
        // 触发一次抓 uuid（锁住，后续不再变）
        val ready = tryExtractUuid()

        // 用官方 uuid 图片。这是微信扫码登录唯一认的形式 ——
        // 二维码内容不能换成授权页 URL，扫那个只会打开网页、不会触发确认。
        val qrUrl = if (ready) wechatQrUrl(uuid) else ""
        val imgBlock = if (ready) {
            """<img id="qrImg" src="$qrUrl" alt="二维码"
                     onerror="document.getElementById('qrWrap').style.display='none';
                              document.getElementById('qrErr').style.display='block'">"""
        } else {
            ""
        }
        val errBlock = if (ready) {
            """<div id="qrErr" class="err" style="display:none">二维码加载失败，请返回应用重试</div>"""
        } else {
            """<div class="err">正在获取二维码…</div>"""
        }

        return """
            <!doctype html><html><head><meta charset="utf-8">
            <meta name="viewport" content="width=device-width,initial-scale=1">
            <title>使用微信扫码登录 Loomy</title>
            <style>
              *{box-sizing:border-box}
              body{margin:0;min-height:100vh;display:flex;align-items:center;
                   justify-content:center;background:#F6F6F7;
                   font-family:-apple-system,system-ui,"PingFang SC",sans-serif;color:#1F1F1F}
              .card{width:100%;max-width:520px;background:#fff;border-radius:16px;
                    padding:30px 32px 32px;box-shadow:0 2px 16px rgba(0,0,0,.06);text-align:center}
              h1{font-size:20px;font-weight:600;margin:0 0 6px}
              .sub{font-size:13px;color:#8A8A8E;margin:0 0 22px}
              #qrWrap{width:280px;height:280px;margin:0 auto;background:#fff;
                      border:1px solid #EDEDF0;border-radius:12px;padding:12px}
              #qrWrap img{width:100%;height:100%;display:block}
              .status{font-size:13px;color:#8A8A8E;margin-top:16px;min-height:18px}
              .status.ok{color:#12A150}.status.err{color:#D93025}
              .err{font-size:13px;color:#D93025;padding:80px 0}

              /* 绑手机区：默认隐藏，扫码返回 need_phone 时淡入 */
              #bindBox{display:none;margin-top:8px;text-align:left}
              #bindBox.on{display:block}
              .tip{font-size:13px;color:#8A8A8E;line-height:1.6;margin-bottom:14px;
                   background:#F7F7F9;border-radius:8px;padding:12px 14px}
              label{display:block;font-size:13px;color:#8A8A8E;margin:14px 0 6px}
              .row{display:flex;gap:10px}
              input{flex:1;width:100%;padding:12px 14px;border:1px solid #E2E2E5;
                    border-radius:8px;font-size:15px;outline:none}
              input:focus{border-color:#7C5CFF}
              button{border:none;border-radius:8px;font-size:15px;cursor:pointer;
                     padding:12px 18px;background:#7C5CFF;color:#fff;font-weight:500}
              button:disabled{opacity:.55;cursor:default}
              button.ghost{background:#F2F2F4;color:#1F1F1F}
              .submit{width:100%;margin-top:20px;padding:14px;font-size:16px}
            </style></head><body>
            <div class="card">
              <h1>使用微信扫码登录 Loomy</h1>
              <p class="sub">打开微信扫一扫，扫描下方二维码</p>

              <div id="qrWrap">$imgBlock</div>
              $errBlock
              <div class="status" id="status">等待扫码…</div>

              <div id="bindBox">
                <div class="tip">这个微信还没有绑定手机号。<br>补一次短信验证码即可继续登录。</div>
                <label>手机号</label>
                <div class="row">
                  <input id="phone" type="tel" inputmode="numeric" maxlength="11"
                         placeholder="请输入 11 位手机号">
                  <button id="sendBtn" type="button">获取验证码</button>
                </div>
                <label>验证码</label>
                <input id="code" type="text" inputmode="numeric" maxlength="6"
                       placeholder="请输入 6 位验证码">
                <button id="bindBtn" class="submit" type="button">绑定并登录</button>
                <div class="status" id="bindStatus"></div>
              </div>
            </div>

            <script>
            (function(){
              var statusEl=document.getElementById('status'),
                  bindBox=document.getElementById('bindBox'),
                  bindStatus=document.getElementById('bindStatus'),
                  phone=document.getElementById('phone'),
                  codeEl=document.getElementById('code'),
                  sendBtn=document.getElementById('sendBtn'),
                  bindBtn=document.getElementById('bindBtn');

              var timer=null;

              function setStatus(t,tone){
                statusEl.textContent=t||'';
                statusEl.className='status'+(tone?(' '+tone):'');
              }
              function setBindStatus(t,tone){
                bindStatus.textContent=t||'';
                bindStatus.className='status'+(tone?(' '+tone):'');
              }
              function post(path,body){
                return fetch(path,{method:'POST',headers:{'Content-Type':'application/json'},
                                   body:JSON.stringify(body)}).then(function(r){return r.json()});
              }

              function pollOnce(){
                fetch('/poll',{cache:'no-store'}).then(function(r){return r.json()})
                .then(function(d){
                  switch(d.status){
                    case 'success':
                      setStatus('登录成功，可以关闭此页面了','ok');
                      if(timer){clearInterval(timer);timer=null;}
                      break;
                    case 'logging':
                      setStatus('已扫码，请在微信中确认…');
                      break;
                    case 'canceled':
                      setStatus('已在手机上取消登录','err');
                      if(timer){clearInterval(timer);timer=null;}
                      break;
                    case 'expired':
                      setStatus('二维码已失效，请返回应用重新打开','err');
                      if(timer){clearInterval(timer);timer=null;}
                      break;
                    case 'need_phone':
                      // 扫码成功，但这个微信没绑手机号：展开绑定区
                      setStatus('扫码成功，还需绑定手机号','ok');
                      bindBox.className='on';
                      if(timer){clearInterval(timer);timer=null;}
                      break;
                    case 'error':
                      setStatus('登录失败，请返回应用重试','err');
                      if(timer){clearInterval(timer);timer=null;}
                      break;
                    default:
                      setStatus('等待扫码…');
                  }
                }).catch(function(){/* 偶发失败不打断，下一轮继续 */});
              }
              timer=setInterval(pollOnce,2500); pollOnce();

              sendBtn.onclick=function(){
                var p=(phone.value||'').trim();
                if(!/^1[3-9]\d{9}$/.test(p)){ setBindStatus('请输入有效的 11 位手机号','err'); return; }
                sendBtn.disabled=true; setBindStatus('发送中…');
                post('/bind/send',{phone:p}).then(function(d){
                  setBindStatus(d.ok?'验证码已发送，请查看短信':(d.message||'发送失败'),
                                d.ok?'ok':'err');
                }).catch(function(){ setBindStatus('发送失败，请检查网络','err'); })
                  .finally(function(){ sendBtn.disabled=false; });
              };

              bindBtn.onclick=function(){
                var c=(codeEl.value||'').trim();
                if(c.length<4){ setBindStatus('请输入收到的短信验证码','err'); return; }
                bindBtn.disabled=true; setBindStatus('绑定中…');
                post('/bind/submit',{code:c}).then(function(d){
                  if(d.ok){
                    setBindStatus('登录成功，可以关闭此页面了','ok');
                    setStatus('登录成功，可以关闭此页面了','ok');
                  } else {
                    setBindStatus(d.message||'绑定失败','err');
                  }
                }).catch(function(){ setBindStatus('绑定失败，请检查网络','err'); })
                  .finally(function(){ bindBtn.disabled=false; });
              };
            })();
            </script></body></html>
        """.trimIndent()
    }

    /** 微信官方二维码图片地址 */
    private fun wechatQrUrl(uuid: String): String =
        "https://open.weixin.qq.com/connect/qrcode/${ChannelClient.enc(uuid)}"

    /**
     * 从微信授权页 HTML 里抠二维码 uuid —— **只抓一次，抓到就锁住**。
     *
     * 微信每次返回的授权页都带一个新的 uuid，而 uuid 是这一个二维码的身份。
     * 反复重抓会让「画出来的二维码」和「轮询的 uuid」不是同一个，
     * 表现就是扫码后毫无反应。这是之前登不上的首要原因。
     */
    private fun tryExtractUuid(): Boolean {
        if (uuid.isNotBlank()) return true

        val html = runCatching {
            ChannelHttp.getRaw(
                wxAuthUrl,
                mapOf("User-Agent" to WECHAT_UA, "Referer" to "https://open.weixin.qq.com/"),
            )
        }.getOrNull().orEmpty()

        if (html.isBlank()) return false

        val fromImg = Regex("/connect/qrcode/([A-Za-z0-9_\\-=+/]+)").find(html)
            ?.groupValues?.getOrNull(1)
        val fromPoll = Regex("l/qrconnect\\?uuid=([A-Za-z0-9_\\-=+/]+)").find(html)
            ?.groupValues?.getOrNull(1)

        val candidate = fromImg ?: fromPoll ?: return false
        if (candidate.length !in 6..64) return false

        synchronized(this) {
            if (uuid.isBlank()) uuid = candidate
        }
        return true
    }

    /** 兼容旧调用：补发短信验证码 */
    fun sendBindSms(rcode: String, phone: String): String =
        LoomyAccount.bindSendMsg(rcode, phone)

    /** 兼容旧调用：校验短信完成登录 */
    fun submitBindSms(rcode: String, smsCode: String, msgid: String): LoginResult =
        LoomyAccount.bindCheckCode(rcode, smsCode, msgid)
}

/** 小工具：随机十六进制串与 UUID */
internal object UUIDCompat {
    fun randomHex(n: Int): String {
        val bytes = ByteArray(n)
        java.security.SecureRandom().nextBytes(bytes)
        return bytes.joinToString("") { "%02x".format(it) }
    }

    fun uuid(): String = java.util.UUID.randomUUID().toString()
}