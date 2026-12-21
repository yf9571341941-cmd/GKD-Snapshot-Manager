package com.yf.gkdmanager

import android.util.Base64
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.google.gson.GsonBuilder
import com.google.gson.JsonArray
import com.google.gson.JsonParser
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import java.util.concurrent.TimeUnit

private const val RM_API = "https://api.github.com/repos/yf9571341941-cmd/My-GKD-Subscription/contents/custom/gkd.json5"
private val rmHttp = OkHttpClient.Builder().connectTimeout(20, TimeUnit.SECONDS).readTimeout(30, TimeUnit.SECONDS).build()
private data class RMRule(val gi:Int, val ri:Int, val group:String, val matches:String, val key:String)

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun RuleManagementScreen(token:String, onTokenChange:(String)->Unit) {
    val scope = rememberCoroutineScope()
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    var secret by remember(token) { mutableStateOf(token) }
    var source by remember { mutableStateOf<String?>(null) }
    var sha by remember { mutableStateOf<String?>(null) }
    var appList by remember { mutableStateOf<List<Pair<String,String>>>(emptyList()) }
    var appId by remember { mutableStateOf("") }
    var rules by remember { mutableStateOf<List<RMRule>>(emptyList()) }
    var expanded by remember { mutableStateOf(false) }
    var busy by remember { mutableStateOf(false) }
    var error by remember { mutableStateOf<String?>(null) }
    var status by remember { mutableStateOf("读取主订阅后，选择应用并管理规则。") }
    var confirmRule by remember { mutableStateOf<RMRule?>(null) }
    var confirmApp by remember { mutableStateOf(false) }
    var pending by remember { mutableStateOf<String?>(null) }
    var pendingInfo by remember { mutableStateOf("") }
    var buildProgress by remember { mutableStateOf<SubscriptionBuildProgress?>(null) }

    fun refresh(text:String, id:String) {
        val root=JsonParser.parseString(text).asJsonObject
        val app=root.getAsJsonArray("apps")?.firstOrNull { it.asJsonObject.get("id")?.asString==id }?.asJsonObject
        rules=buildList {
            (app?.getAsJsonArray("groups") ?: JsonArray()).forEachIndexed { gi, ge ->
                val g=ge.asJsonObject
                (g.getAsJsonArray("rules") ?: JsonArray()).forEachIndexed { ri,re ->
                    val r=re.asJsonObject
                    add(RMRule(gi,ri,g.get("name")?.asString ?: "未命名规则",r.get("matches")?.asString ?: "(无 matches)",r.get("key")?.toString() ?: ri.toString()))
                }
            }
        }
    }

    fun load() {
        if(secret.isBlank()){error="请填写 GitHub Token";return}
        busy=true; error=null
        scope.launch {
            try {
                val pair=withContext(Dispatchers.IO){RMApi.read(secret.trim())}
                val root=JsonParser.parseString(pair.first).asJsonObject
                appList=(root.getAsJsonArray("apps") ?: JsonArray()).mapNotNull {
                    runCatching { val a=it.asJsonObject; a.get("name")?.asString.orEmpty().ifBlank { a.get("id").asString } to a.get("id").asString }.getOrNull()
                }.sortedBy{it.first.lowercase()}
                source=pair.first; sha=pair.second
                if(appId !in appList.map{it.second}) appId=appList.firstOrNull()?.second.orEmpty()
                if(appId.isNotBlank()) refresh(pair.first,appId) else rules=emptyList()
                onTokenChange(secret)
                status="已读取 ${appList.size} 个应用，当前应用 ${rules.size} 条规则。"
            } catch(t:Throwable){error=t.message ?: "读取失败"} finally{busy=false}
        }
    }

    fun prepareDelete(rule:RMRule?) {
        try {
            val root=JsonParser.parseString(source ?: throw IllegalStateException("请先读取订阅")).asJsonObject
            val apps=root.getAsJsonArray("apps")
            val app=apps.firstOrNull{it.asJsonObject.get("id")?.asString==appId}?.asJsonObject ?: throw IllegalStateException("找不到应用")
            if(rule==null){
                apps.remove(app); pendingInfo="删除所选应用及其全部规则。"
            } else {
                val groups=app.getAsJsonArray("groups")
                val group=groups.get(rule.gi).asJsonObject
                val rs=group.getAsJsonArray("rules")
                if(rs.get(rule.ri).asJsonObject.get("matches")?.asString!=rule.matches) throw IllegalStateException("规则已变化，请重新读取")
                rs.remove(rule.ri)
                if(rs.size()==0) groups.remove(rule.gi)
                if(groups.size()==0) apps.remove(app)
                pendingInfo="删除规则组「${rule.group}」中的：${rule.matches}"
            }
            pending=GsonBuilder().setPrettyPrinting().disableHtmlEscaping().create().toJson(root)+"\n"
        } catch(t:Throwable){error=t.message ?: "无法生成删除预览"}
    }

    fun commit() {
        val content=pending ?: return
        val oldSha=sha ?: run{error="请重新读取订阅";return}
        busy=true; error=null
        scope.launch {
            try {
                val latest=withContext(Dispatchers.IO){RMApi.read(secret.trim())}
                if(latest.second!=oldSha) throw IllegalStateException("订阅文件已被其他提交更新，请重新读取后再操作")
                val commitSha=withContext(Dispatchers.IO){RMApi.write(secret.trim(),content,oldSha,pendingInfo)}
                source=content; sha=null; pending=null
                if(appId.isNotBlank()) refresh(content,appId)
                status="变更已提交，正在跟踪主订阅构建状态。"
                buildProgress=SubscriptionBuildProgress("等待构建启动","源文件已提交，正在等待 GitHub Actions…")
                launch {
                    SubscriptionBuildMonitor.watch(secret.trim(),commitSha) { progress -> buildProgress=progress }
                }
            }catch(t:Throwable){error=t.message ?: "提交失败"}finally{busy=false}
        }
    }

    confirmRule?.let { r -> AlertDialog(
        onDismissRequest={confirmRule=null}, title={Text("删除这条规则？")},
        text={Text("${r.group}\n${r.matches}\n\n只删除当前选中的规则。")},
        confirmButton={TextButton(onClick={prepareDelete(r);confirmRule=null}){Text("继续")}},
        dismissButton={TextButton(onClick={confirmRule=null}){Text("取消")}}
    )}
    if(confirmApp) AlertDialog(
        onDismissRequest={confirmApp=false}, title={Text("清理该应用全部规则？")},
        text={Text("将删除所选应用下的全部规则组和规则，不影响其他应用。")},
        confirmButton={TextButton(onClick={prepareDelete(null);confirmApp=false}){Text("继续")}},
        dismissButton={TextButton(onClick={confirmApp=false}){Text("取消")}}
    )
    pending?.let { AlertDialog(
        onDismissRequest={pending=null}, title={Text("删除预览")},
        text={Text("$pendingInfo\n\n目标：custom/gkd.json5\n不会修改订阅 ID、version、checkUpdateUrl。")},
        confirmButton={TextButton(onClick={commit()},enabled=!busy){Text("确认提交")}},
        dismissButton={TextButton(onClick={pending=null}){Text("取消")}}
    )}

    Column(Modifier.fillMaxSize().padding(16.dp), verticalArrangement=Arrangement.spacedBy(10.dp)) {
        Text("规则管理",style=MaterialTheme.typography.titleLarge,fontWeight=FontWeight.Bold)
        OutlinedTextField(secret,{secret=it;onTokenChange(it)},modifier=Modifier.fillMaxWidth(),label={Text("GitHub Token")},singleLine=true)
        Button(onClick={ load() },enabled=!busy,modifier=Modifier.fillMaxWidth()){Text(if(busy)"处理中…" else "读取 / 刷新主订阅")}
        if(busy) LinearProgressIndicator(Modifier.fillMaxWidth())
        if(appList.isNotEmpty()) {
            ExposedDropdownMenuBox(expanded=expanded,onExpandedChange={expanded=it}) {
                OutlinedTextField(appList.firstOrNull{it.second==appId}?.first ?: "选择应用",{},readOnly=true,label={Text("选择应用")},modifier=Modifier.menuAnchor().fillMaxWidth())
                ExposedDropdownMenu(expanded=expanded,onDismissRequest={expanded=false}) {
                    appList.forEach{(name,id)->DropdownMenuItem(text={Text("$name · $id")},onClick={appId=id;source?.let{refresh(it,id)};expanded=false})}
                }
            }
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween) {
                OutlinedButton(onClick={confirmApp=true},enabled=!busy&&rules.isNotEmpty()){Text("清理该应用全部规则")}
                Text("${rules.size} 条规则",modifier=Modifier.padding(top=12.dp))
            }
        }
        buildProgress?.let { p ->
            Card(Modifier.fillMaxWidth()) {
                Column(Modifier.padding(12.dp), verticalArrangement=Arrangement.spacedBy(6.dp)) {
                    Text(p.phase, fontWeight=FontWeight.Bold)
                    Text(p.detail, style=MaterialTheme.typography.bodySmall)
                    p.fraction?.let { LinearProgressIndicator(progress={it.coerceIn(0f,1f)}, modifier=Modifier.fillMaxWidth()) }
                    if (p.finished && p.success == true) Text("现在可以到 GKD 中更新订阅。", color=MaterialTheme.colorScheme.primary)
                    p.runUrl?.let { url ->
                        TextButton(onClick={ uriHandler.openUri(url) }) { Text("查看 GitHub 构建详情") }
                    }
                }
            }
        }
        error?.let{Text(it,color=MaterialTheme.colorScheme.error)}
        Text(status,color=MaterialTheme.colorScheme.primary,style=MaterialTheme.typography.bodySmall)
        if(source!=null&&rules.isEmpty()) Text("该应用没有规则。")
        LazyColumn(Modifier.weight(1f),verticalArrangement=Arrangement.spacedBy(8.dp)) {
            items(rules,key={"${it.gi}-${it.ri}-${it.key}"}){r->
                Card(Modifier.fillMaxWidth()){
                    Column(Modifier.padding(12.dp)) {
                        Text(r.group,fontWeight=FontWeight.SemiBold)
                        Text("Key ${r.key}",style=MaterialTheme.typography.labelSmall)
                        Text(r.matches,style=MaterialTheme.typography.bodySmall)
                        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.End){
                            TextButton(onClick={confirmRule=r},enabled=!busy){Text("删除此规则")}
                        }
                    }
                }
            }
        }
    }
}

private object RMApi {
    fun read(token:String):Pair<String,String>{
        val req=Request.Builder().url(RM_API).header("Accept","application/vnd.github+json").header("Authorization","Bearer $token").get().build()
        rmHttp.newCall(req).execute().use{res->
            val body=res.body?.string().orEmpty()
            if(!res.isSuccessful) error("GitHub 读取失败 HTTP ${res.code}: ${msg(body)}")
            val json=JSONObject(body)
            return Base64.decode(json.getString("content").replace("\n",""),Base64.DEFAULT).toString(Charsets.UTF_8) to json.getString("sha")
        }
    }
    fun write(token:String,content:String,sha:String,info:String):String{
        val body=JSONObject().put("message","chore: $info").put("content",Base64.encodeToString(content.toByteArray(Charsets.UTF_8),Base64.NO_WRAP)).put("sha",sha)
        val req=Request.Builder().url(RM_API).header("Accept","application/vnd.github+json").header("Authorization","Bearer $token").put(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        rmHttp.newCall(req).execute().use{res->
            val text=res.body?.string().orEmpty()
            if(!res.isSuccessful)error("GitHub 提交失败 HTTP ${res.code}: ${msg(text)}")
            return JSONObject(text).getJSONObject("commit").getString("sha")
        }
    }
    private fun msg(body:String)=runCatching{JSONObject(body).optString("message",body.take(200))}.getOrDefault(body.take(200))
}
