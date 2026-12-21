package com.hector.musicalibre

import android.content.Intent
import android.net.Uri
import android.provider.OpenableColumns
import android.widget.FrameLayout
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.shape.*
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.lifecycle.lifecycleScope
import androidx.media3.common.Player
import androidx.media3.common.MediaItem
import androidx.media3.common.AudioAttributes
import androidx.media3.common.PlaybackException
import androidx.media3.exoplayer.ExoPlayer
import androidx.room.*
import androidx.room.Query
import coil.compose.AsyncImage
import coil.imageLoader
import coil.request.ImageRequest
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.Flow
import org.json.JSONArray
import org.json.JSONObject

@Entity(tableName="library",primaryKeys=["kind","keyId"])
data class Entry(val kind:String,val keyId:String,val json:String,val stamp:Long=System.currentTimeMillis())
@Dao interface LibraryDao {
    @Query("SELECT * FROM library ORDER BY stamp DESC") fun observe():Flow<List<Entry>>
    @Insert(onConflict=OnConflictStrategy.REPLACE) suspend fun put(entry:Entry)
    @Insert(onConflict=OnConflictStrategy.IGNORE) suspend fun migrate(entries:List<Entry>)
    @Query("DELETE FROM library WHERE kind=:kind AND keyId=:id") suspend fun remove(kind:String,id:String)
    @Query("DELETE FROM library WHERE kind='recent'") suspend fun clearHistory()
    @Query("DELETE FROM library WHERE kind='recent' AND keyId NOT IN (SELECT keyId FROM library WHERE kind='recent' ORDER BY stamp DESC LIMIT 40)") suspend fun trim()
}
@Database(entities=[Entry::class],version=1,exportSchema=false)
abstract class LibraryDb:RoomDatabase(){ abstract fun tracks():LibraryDao }

data class Song(val id:String,val title:String,val artist:String,val duration:String=""){
    val art get()="https://i.ytimg.com/vi/$id/hqdefault.jpg"
    fun json()=JSONObject().put("id",id).put("title",title).put("artist",artist).put("duration",duration)
}
private fun JSONObject.song()=Song(optString("id"),optString("title"),optString("artist"),optString("duration"))
private fun JSONArray?.songs():List<Song> = if(this==null) emptyList() else
    (0 until length()).mapNotNull{optJSONObject(it)?.song()}.filter{it.id.matches(Regex("[a-zA-Z0-9_-]{11}"))}
private fun List<Song>.json()=JSONArray(map{it.json()}).toString()
private fun String.quote()=JSONObject.quote(this)
private val accent=Color(0xFFFF4268)
private val muted=Color(0xFFC1BDC4)
private val tabs=listOf("Principal","Buscar","Biblioteca")
private fun time(s:Float)="%d:%02d".format(s.toInt()/60,s.toInt()%60)

class NativePlayer(private val host:MainActivity){
    private val scope=host.lifecycleScope
    private val db=Room.databaseBuilder(host.applicationContext,LibraryDb::class.java,"music.db").build()
    private val dao=db.tracks()
    private val entries=dao.observe()
    private var library by mutableStateOf(emptyList<Entry>())
    private var state by mutableStateOf(JSONObject())
    private var local by mutableStateOf<Song?>(null)
    private var localPlaying by mutableStateOf(false)
    private var error by mutableStateOf("")
    private var screen by mutableIntStateOf(0)
    private var panel by mutableIntStateOf(0)
    private var query by mutableStateOf("")
    private var pos by mutableFloatStateOf(0f)
    private var total by mutableFloatStateOf(0f)
    private var dragging by mutableStateOf(false)
    private var lastId=""
    private var disposed=false
    private var wasPlaying=false
    private var lastTitle=""
    private var exo:ExoPlayer?=null
    private var connected by mutableStateOf(false)
    private val current get()=local?:state.optJSONObject("current")?.song()
    private val playing get()=if(local!=null)localPlaying else state.optBoolean("playing")
    private val picker=host.registerForActivityResult(ActivityResultContracts.OpenDocument()){uri->
        if(uri!=null)openFile(uri)
    }
    fun mount(root:FrameLayout){
        root.addView(ComposeView(host).apply{setContent{App()}},FrameLayout.LayoutParams(-1,-1))
        scope.launch{entries.collect{library=it}}
    }
    private fun js(code:String){
        if(!disposed&&connected)host.web.evaluateJavascript(code,null)
    }
    fun connected(){
        connected=true
        read()
        val prefs=host.getPreferences(0)
        if(!prefs.getBoolean("roomImported",false))host.web.evaluateJavascript("legacy()"){raw->
            val old=runCatching{JSONObject(raw)}.getOrNull()?:return@evaluateJavascript
            val rows=mutableListOf<Entry>()
            for(k in listOf("favorites","recent"))old.optJSONArray(k).songs().forEachIndexed{i,t->
                rows+=Entry(k,t.id,t.json().toString(),System.currentTimeMillis()-i)
            }
            old.optJSONArray("mixes")?.let{arr->
                for(i in 0 until arr.length()){
                    val q=arr.optJSONArray(i).songs()
                    if(q.isNotEmpty())rows+=Entry("mix",q.first().id,q.json(),System.currentTimeMillis()-i)
                }
            }
            scope.launch{dao.migrate(rows);prefs.edit().putBoolean("roomImported",true).apply()}
        }
    }
    fun read(){
        if(disposed||!connected)return
        host.web.evaluateJavascript("snapshot()"){raw->
            if(disposed)return@evaluateJavascript
            val next=runCatching{JSONObject(raw)}.getOrNull()?:return@evaluateJavascript
            state=next
            next.optJSONArray("preview")?.let{a->
                for(i in 0 until a.length()){
                    val id=a.optString(i)
                    if(id.matches(Regex("[a-zA-Z0-9_-]{11}")))host.imageLoader.enqueue(
                        ImageRequest.Builder(host).data("https://i.ytimg.com/vi/$id/hqdefault.jpg").size(300).build())
                }
            }
            if(local==null)sync()
        }
    }
    private fun sync(){
        val t=current
        if(t==null){
            if(lastTitle.isNotEmpty())host.publish(null,null,false)
            lastTitle="";lastId="";wasPlaying=false;panel=0;return
        }
        if(t.id!=lastId||t.title!=lastTitle||playing!=wasPlaying){
            if(t.id!=lastId){pos=0f;total=0f;dragging=false}
            if(playing&&local==null&&(lastId!=t.id||!wasPlaying))scope.launch{
                dao.put(Entry("recent",t.id,t.json().toString()));dao.trim()
            }
            lastId=t.id;lastTitle=t.title;wasPlaying=playing
            host.publish(t.title,t.artist,playing)
        }
    }
    private fun releaseFile(){
        exo?.release();exo=null;local=null;localPlaying=false;error=""
    }
    private fun openFile(uri:Uri){
        releaseFile();js("stopTrack()")
        val name=runCatching{host.contentResolver.query(uri,arrayOf(OpenableColumns.DISPLAY_NAME),null,null,null)?.use{
            if(it.moveToFirst())it.getString(0) else null
        }}.getOrNull()?:"Archivo de audio"
        local=Song(uri.toString(),name,"En este dispositivo")
        val p=ExoPlayer.Builder(host).build()
        exo=p
        p.setAudioAttributes(AudioAttributes.DEFAULT,true)
        p.addListener(object:Player.Listener{
            override fun onIsPlayingChanged(isPlaying:Boolean){
                if(p===exo){localPlaying=isPlaying;sync()}
            }
            override fun onPlayerError(e:PlaybackException){if(p===exo)error="No se pudo abrir este audio."}
        })
        p.setMediaItem(MediaItem.fromUri(uri));p.prepare();p.play();sync();panel=1
    }
    fun link(value:String){releaseFile();js("openLink("+value.quote()+")")}
    fun control(action:String){
        val p=exo
        if(p==null)js("control("+action.quote()+")")
        else when(action){
            "play"->{if(p.playbackState==Player.STATE_ENDED)p.seekTo(0);p.play()}
            "pause"->p.pause()
            else->p.seekTo(0)
        }
    }
    private fun play(t:Song){
        releaseFile();js("start("+t.json()+")")
    }
    private fun playlist(items:List<Song>,index:Int,label:String){
        releaseFile();js("playList("+items.json()+","+index+","+label.quote()+")")
    }
    private fun close(){
        releaseFile();js("stopTrack()");panel=0
        host.publish(null,null,false)
    }
    fun dispose(){disposed=true;releaseFile();db.close()}
    private fun fav(t:Song)=library.any{it.kind=="favorites"&&it.keyId==t.id}
    private fun toggle(t:Song){
        scope.launch{
            if(fav(t))dao.remove("favorites",t.id) else dao.put(Entry("favorites",t.id,t.json().toString()))
        }
    }
    private fun page(index:Int){
        screen=index;js("tab="+tabs[index].quote()+";scheduleWarm();render()")
    }
    private fun updatePosition(){
        if(dragging)return
        val p=exo
        if(p!=null){pos=p.currentPosition/1000f;total=p.duration.coerceAtLeast(0)/1000f}
        else if(connected)host.web.evaluateJavascript("position()"){raw->
            if(!dragging&&local==null)runCatching{val a=JSONArray(raw);pos=a.getDouble(0).toFloat();total=a.getDouble(1).toFloat()}
        }
    }
    @Composable private fun cover(t:Song,size:Int){
        val m=Modifier.size(size.dp).clip(RoundedCornerShape(8.dp)).background(Color(0xFF542133))
        if(t.id.startsWith("content:"))Box(m,contentAlignment=Alignment.Center){Text("♫",fontSize=36.sp)}
        else AsyncImage(t.art,null,m,contentScale=ContentScale.Crop)
    }
    @Composable private fun label(t:Song,modifier:Modifier){
        Column(modifier){
            Text(t.title,maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.SemiBold)
            Text(t.artist+(if(t.duration.isEmpty())"" else " · "+t.duration),color=muted,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
    @Composable private fun row(t:Song,active:Boolean=false,action:()->Unit){
        Row(Modifier.fillMaxWidth().background(if(active)Color(0xFF621B2D) else Color.Transparent)
            .clickable(onClick=action).padding(horizontal=16.dp,vertical=7.dp),verticalAlignment=Alignment.CenterVertically){
            cover(t,52);Spacer(Modifier.width(12.dp));label(t,Modifier.weight(1f))
            IconButton({toggle(t)}){Icon(if(fav(t))Icons.Default.Favorite else Icons.Default.FavoriteBorder,"Favorito",tint=if(fav(t))accent else muted)}
        }
    }
    @Composable private fun headline(s:String){
        Text(s,Modifier.padding(16.dp,14.dp),fontSize=22.sp,fontWeight=FontWeight.Bold)
    }
    @Composable private fun home(){
        val songs=remember(state){state.optJSONArray("feed").songs()}
        val mood=state.optString("mood")
        val listState=rememberLazyListState()
        LaunchedEffect(mood){listState.scrollToItem(0)}
        LazyColumn(state=listState,modifier=Modifier.fillMaxSize()){
            item{Row(Modifier.padding(16.dp,10.dp),verticalAlignment=Alignment.CenterVertically){
                Box(Modifier.size(34.dp).background(accent,CircleShape),contentAlignment=Alignment.Center){Text("♫",fontSize=22.sp)}
                Text("PlayMusic",Modifier.weight(1f).padding(start=9.dp),fontWeight=FontWeight.Black,fontSize=25.sp)
                IconButton({page(1)}){Icon(Icons.Default.Search,"Buscar")}
            }}
            item{LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                val names=state.optJSONArray("categories")
                items(names?.length()?:0){i->
                    val name=names!!.getString(i)
                    FilterChip(mood==name,{js("mood="+(if(mood==name)"" else name).quote()+";refresh()")},{Text(name)})
                }
            }}
            if(songs.isEmpty())item{
                Text(state.optString("feedState","Cargando música…"),Modifier.padding(16.dp),color=muted)
                if(connected)TextButton({js("refresh(true)")}){Text("Reintentar")}
            } else {
                item{
                    LazyRow(contentPadding=PaddingValues(16.dp),horizontalArrangement=Arrangement.spacedBy(10.dp)){
                        items(songs.chunked(9)){chunk->
                            Column(Modifier.fillParentMaxWidth(),verticalArrangement=Arrangement.spacedBy(5.dp)){
                                chunk.chunked(3).forEach{line->
                                    Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                                        line.forEach{t->
                                            Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(9.dp)).background(Color(0xFF36202E))
                                                .clickable{if(mood.isEmpty())play(t)else playlist(songs,songs.indexOf(t),mood)}){
                                                AsyncImage(t.art,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
                                                Text(t.title,Modifier.align(Alignment.BottomStart).fillMaxWidth().background(
                                                    Brush.verticalGradient(listOf(Color.Transparent,Color.Black))).padding(7.dp,10.dp),
                                                    maxLines=1,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold,fontSize=12.sp)
                                            }
                                        }
                                        repeat(3-line.size){Spacer(Modifier.weight(1f))}
                                    }
                                }
                            }
                        }
                    }
                }
                val title=mood.ifEmpty{"Mixes de canciones"}
                item{Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween,verticalAlignment=Alignment.CenterVertically){
                    Text(title,Modifier.weight(1f).padding(start=16.dp),fontSize=20.sp,fontWeight=FontWeight.Bold)
                    TextButton({playlist(songs,0,title)}){Text("Reproducir todo")}
                }}
                itemsIndexed(songs){i,t->row(t){if(mood.isEmpty())play(t)else playlist(songs,i,title)}}
            }
        }
    }
    @Composable private fun search(){
        val focus=LocalFocusManager.current
        val submit={
            focus.clearFocus()
            val q=query.trim()
            if(q.isNotEmpty()){
                if(q.startsWith("https://")&&(q.contains("youtube.com/")||q.contains("youtu.be/")))link(q)
                else js("search("+q.quote()+")")
            }
        }
        Column{
            OutlinedTextField(query,{query=it.take(160)},modifier=Modifier.fillMaxWidth().padding(16.dp),singleLine=true,
                placeholder={Text("Canción, artista o enlace")},shape=RoundedCornerShape(26.dp),
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={submit()}),
                trailingIcon={IconButton({submit()}){Icon(Icons.Default.Search,"Buscar")}})
            val msg=state.optString("notice")
            if(msg.isNotBlank())Text(msg,Modifier.padding(16.dp))
            LazyColumn{items(state.optJSONArray("results").songs()){t->row(t){play(t)}}}
        }
    }
    @Composable private fun collection(){
        LazyColumn(Modifier.fillMaxSize()){
            item{headline("Biblioteca")}
            item{FilledTonalButton({picker.launch(arrayOf("audio/*"))},Modifier.padding(horizontal=16.dp)){
                Text("Abrir audio del teléfono")
            }}
            val mixes=library.filter{it.kind=="mix"}
            if(mixes.isNotEmpty())item{headline("Listas guardadas")}
            items(mixes){entry->
                val tracks=JSONArray(entry.json).songs()
                if(tracks.isNotEmpty())Row(Modifier.fillMaxWidth().clickable{playlist(tracks,0,tracks.first().title);panel=2}
                    .padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                    cover(tracks.first(),52);Spacer(Modifier.width(10.dp))
                    label(tracks.first().copy(artist="${tracks.size} canciones",duration=""),Modifier.weight(1f))
                    IconButton({scope.launch{dao.remove("mix",entry.keyId)}}){Icon(Icons.Default.Delete,"Eliminar lista")}
                }
            }
            for(kind in listOf("favorites","recent")){
                val tracks=library.filter{it.kind==kind}.map{JSONObject(it.json).song()}
                val title=if(kind=="favorites")"Favoritos" else "Historial"
                item{headline(title)}
                if(tracks.isEmpty())item{Text(if(kind=="favorites")"Toca el corazón para guardar una canción." else "Aquí aparecerá tu música reciente.",Modifier.padding(horizontal=16.dp),color=muted)}
                itemsIndexed(tracks){i,t->row(t){playlist(tracks,i,title)}}
                if(kind=="recent"&&tracks.isNotEmpty())item{TextButton({scope.launch{dao.clearHistory()}}){Text("Borrar historial")}}
            }
        }
    }
    @Composable private fun playback(big:Boolean){
        val q=state.optJSONArray("queue")
        Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceEvenly){
            if(big&&local==null)TextButton({js("shuffle=!shuffle;render()")}){Text("⇄",color=if(state.optBoolean("shuffle"))accent else Color.White,fontSize=24.sp)}
            IconButton({control("prev")}){Text("◀Ⅰ",fontSize=16.sp)}
            IconButton({control(if(playing)"pause" else "play")},Modifier.size(if(big)68.dp else 44.dp)
                .background(if(big)Color.White else Color.Transparent,CircleShape)){
                val tint=if(big)Color.Black else Color.White
                if(playing)Text("Ⅱ",color=tint,fontWeight=FontWeight.Black,fontSize=24.sp)
                else Icon(Icons.Default.PlayArrow,"Reproducir",Modifier.size(if(big)42.dp else 30.dp),tint=tint)
            }
            IconButton({control("next")},enabled=local==null&&(q?.length()?:0)>1){Text("▶Ⅰ",fontSize=16.sp)}
            if(big)TextButton({
                if(local==null)js("repeat=!repeat;render()")
                else exo?.let{it.repeatMode=if(it.repeatMode==Player.REPEAT_MODE_ONE)Player.REPEAT_MODE_OFF else Player.REPEAT_MODE_ONE}
            }){Text("↻",color=if(if(local==null)state.optBoolean("repeat") else exo?.repeatMode==Player.REPEAT_MODE_ONE)accent else Color.White,fontSize=25.sp)}
        }
    }
    @Composable private fun mini(t:Song){
        Row(Modifier.fillMaxWidth().background(Color(0xFF1C161D)).clickable{panel=1}.padding(12.dp,7.dp),
            verticalAlignment=Alignment.CenterVertically){
            cover(t,45);Spacer(Modifier.width(10.dp));label(t,Modifier.weight(1f))
            Box(Modifier.width(141.dp)){playback(false)}
        }
    }
    @Composable private fun full(t:Song){
        LaunchedEffect(t.id,playing){
            while(isActive){updatePosition();delay(if(playing)750 else 1800)}
        }
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=18.dp),
            horizontalAlignment=Alignment.CenterHorizontally){
            Row(Modifier.fillMaxWidth(),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                IconButton({panel=0}){Icon(Icons.Default.KeyboardArrowDown,"Minimizar")}
                Text("EN REPRODUCCIÓN",letterSpacing=1.5.sp,fontSize=11.sp)
                IconButton({close()}){Icon(Icons.Default.Close,"Cerrar")}
            }
            BoxWithConstraints(Modifier.fillMaxWidth(.9f).padding(vertical=12.dp),contentAlignment=Alignment.Center){
                cover(t,maxWidth.value.toInt().coerceAtMost(360))
            }
            Row(Modifier.padding(vertical=10.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(t.title,fontSize=23.sp,fontWeight=FontWeight.Bold,maxLines=2,overflow=TextOverflow.Ellipsis)
                    Text(t.artist,color=muted,maxLines=1)
                }
                if(local==null)IconButton({toggle(t)}){Icon(if(fav(t))Icons.Default.Favorite else Icons.Default.FavoriteBorder,"Favorito")}
            }
            if(local==null)Row(horizontalArrangement=Arrangement.spacedBy(10.dp)){
                FilledTonalButton({play(t);panel=2}){Text("Crear mix")}
                FilledTonalButton({panel=2}){Text("Ver cola")}
            }
            val limit=total.coerceAtLeast(1f)
            Slider(pos.coerceIn(0f,limit),{dragging=true;pos=it},valueRange=0f..limit,onValueChangeFinished={
                dragging=false
                if(local==null)js("if(ready)player.seekTo("+pos+",true)")else exo?.seekTo((pos*1000).toLong())
            })
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(time(pos),color=muted);Text(time(total),color=muted)
            }
            playback(true)
            if(local==null)TextButton({panel=2}){Text(state.optString("source").ifEmpty{"A continuación"})}
            Spacer(Modifier.height(20.dp))
        }
    }
    @Composable private fun queue(t:Song){
        val q=state.optJSONArray("queue").songs()
        Column{
            mini(t)
            Row(Modifier.padding(12.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text("Reproduciendo desde",color=muted,fontSize=13.sp)
                    Text(if(state.optBoolean("loading"))"Buscando canciones…" else state.optString("source"),maxLines=2,fontWeight=FontWeight.Bold)
                }
                if(q.size>1){
                    val json=q.json()
                    val saved=library.any{it.kind=="mix"&&it.json==json}
                    FilledTonalButton({scope.launch{dao.put(Entry("mix",q.first().id,json))}},enabled=!saved){
                        Text(if(saved)"Guardada" else "Guardar")
                    }
                }
            }
            LazyColumn{itemsIndexed(q){i,s->row(s,s.id==t.id){js("playTrack(queue[$i])")}}}
        }
    }
    @Composable private fun App(){
        MaterialTheme(colorScheme=darkColorScheme(primary=Color.White,secondaryContainer=Color(0xFF522236),onSecondaryContainer=Color.White)){
            BackHandler{
                when {
                    panel>0->panel--
                    screen!=0->page(0)
                    state.optString("mood").isNotEmpty()->js("mood='';refresh()")
                    else->host.moveTaskToBack(true)
                }
            }
            val t=current
            val bg=if(panel>0)listOf(Color(0xFF541727),Color(0xFF1A060C))
                else listOf(Color(0xFF13333C),Color(0xFF08090A),Color.Black)
            Surface(Modifier.fillMaxSize(),color=Color.Black,contentColor=Color.White){
                Column(Modifier.fillMaxSize().background(Brush.verticalGradient(bg))){
                    val msg=if(local!=null)error else state.optString("message")
                    if(msg.isNotBlank())Text(msg,Modifier.padding(10.dp),color=muted,fontSize=13.sp)
                    if(panel==1&&t!=null)full(t)
                    else if(panel==2&&t!=null)queue(t)
                    else{
                        Box(Modifier.weight(1f).fillMaxWidth()){
                            when(screen){0->home();1->search();else->collection()}
                        }
                        if(t!=null)mini(t)
                        Row(Modifier.fillMaxWidth().background(Color.Black)){
                            tabs.forEachIndexed{i,name->
                                Column(Modifier.weight(1f).clickable{page(i)}.padding(vertical=10.dp),horizontalAlignment=Alignment.CenterHorizontally){
                                    val tint=if(i==screen)Color.White else Color.Gray
                                    Icon(listOf(Icons.Default.Home,Icons.Default.Search,Icons.Default.Favorite)[i],name,tint=tint)
                                    Text(name,fontSize=12.sp,color=tint)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
