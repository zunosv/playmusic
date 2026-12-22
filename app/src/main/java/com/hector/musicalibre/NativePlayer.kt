@file:OptIn(androidx.compose.foundation.ExperimentalFoundationApi::class, androidx.compose.material3.ExperimentalMaterial3Api::class)
package com.hector.musicalibre

import androidx.compose.animation.*
import androidx.compose.animation.core.*
import androidx.compose.foundation.gestures.*
import androidx.compose.foundation.pager.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.*
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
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
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.input.nestedscroll.*
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.unit.Velocity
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
private val accent=Color(0xFFFF284D)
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
    private var fileLoop by mutableStateOf(false)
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
        if(query.isNotBlank())js("typeAhead("+query.quote()+")")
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
        fileLoop=false;exo?.release();exo=null;local=null;localPlaying=false;error=""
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
        p.setMediaItem(MediaItem.fromUri(uri));p.prepare();p.play();sync();settle(1)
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
    private fun openRadio(t:Song){
        val url="https://music.youtube.com/watch?v="+t.id+"&list=RDAMVM"+t.id
        val intent=Intent(Intent.ACTION_VIEW,Uri.parse(url)).setPackage("com.google.android.apps.youtube.music")
        try {
            host.startActivity(intent)
            control("pause")
        } catch(e:android.content.ActivityNotFoundException){
            val copy=host.getSystemService(android.content.ClipboardManager::class.java)
            copy.setPrimaryClip(android.content.ClipData.newPlainText("Radio de YouTube Music",url))
            android.widget.Toast.makeText(host,"YouTube Music no está instalada. Enlace copiado.",android.widget.Toast.LENGTH_LONG).show()
        }
    }
    private fun play(t:Song){
        releaseFile();js("start("+t.json()+")")
    }
    private fun playlist(items:List<Song>,index:Int,label:String){
        releaseFile();js("playList("+items.json()+","+index+","+label.quote()+")")
    }
    private fun close(){
        releaseFile();js("stopTrack()");settle(0)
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
    private val palette=android.util.LruCache<String,Color>(48)
    private val dusk=Color(0xFF183948)
    private suspend fun tone(t:Song):Color {
        if(t.id.startsWith("content:"))return dusk
        palette.get(t.id)?.let{return it}
        val request=ImageRequest.Builder(host).data(t.art).size(96).allowHardware(false).build()
        val drawable=host.imageLoader.execute(request).drawable as? android.graphics.drawable.BitmapDrawable ?:return dusk
        val bitmap=drawable.bitmap
        val result=withContext(Dispatchers.Default){
            val hsv=FloatArray(3)
            val bins=FloatArray(24)
            for(x in 1..15)for(y in 3..13){
                android.graphics.Color.colorToHSV(bitmap.getPixel(bitmap.width*x/16,bitmap.height*y/16),hsv)
                if(hsv[2]>.15f&&hsv[1]>.12f)bins[(hsv[0]/15).toInt().coerceIn(0,23)]+=hsv[1]*hsv[2]
            }
            val index=bins.indices.maxByOrNull{bins[it]}?:0
            if(bins[index]<.25f)Color(0xFF373342)
            else Color(android.graphics.Color.HSVToColor(floatArrayOf(15f*index+7f,.69f,.38f)))
        }
        palette.put(t.id,result)
        return result
    }

    @Composable private fun art(t:Song,modifier:Modifier){
        Box(modifier.clip(RoundedCornerShape(9.dp)).background(Color.White.copy(alpha=.085f)),contentAlignment=Alignment.Center){
            Icon(Icons.Default.MusicNote,null,tint=muted)
            if(!t.id.startsWith("content:"))AsyncImage(t.art,null,Modifier.fillMaxSize(),contentScale=ContentScale.Crop)
        }
    }
    @Composable private fun metadata(t:Song,m:Modifier){
        Column(m){
            Text(t.title,maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=15.sp,fontWeight=FontWeight.SemiBold)
            Text(t.artist+if(t.duration.isEmpty())"" else " · "+t.duration,color=muted,fontSize=13.sp,maxLines=1,overflow=TextOverflow.Ellipsis)
        }
    }
    @Composable private fun heart(t:Song){
        val liked=fav(t)
        IconButton({toggle(t)}){
            Icon(if(liked)Icons.Default.Favorite else Icons.Default.FavoriteBorder,
                if(liked)"Quitar de favoritos" else "Añadir a favoritos",tint=if(liked)accent else Color.White)
        }
    }
    @Composable private fun trackRow(t:Song,action:()->Unit){
        Row(Modifier.fillMaxWidth().clickable(onClick=action).padding(start=16.dp,end=8.dp,top=6.dp,bottom=6.dp),
            verticalAlignment=Alignment.CenterVertically){
            art(t,Modifier.size(52.dp))
            metadata(t,Modifier.weight(1f).padding(horizontal=12.dp))
            heart(t)
        }
    }
    @Composable private fun heading(title:String){
        Text(title,Modifier.padding(16.dp,12.dp),fontWeight=FontWeight.Bold,fontSize=23.sp,letterSpacing=(-.6).sp)
    }
    @Composable private fun loadingTiles(){
        val anim=rememberInfiniteTransition(label="Carga")
        val opacity by anim.animateFloat(.06f,.17f,infiniteRepeatable(tween(760),RepeatMode.Reverse),label="Portadas")
        Column(Modifier.padding(16.dp),verticalArrangement=Arrangement.spacedBy(5.dp)){
            repeat(3){
                Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                    repeat(3){Spacer(Modifier.weight(1f).aspectRatio(1f).background(Color.White.copy(alpha=opacity),RoundedCornerShape(8.dp)))}
                }
            }
        }
    }
    @Composable private fun shelves(songs:List<Song>){
        val pages=remember(songs){songs.chunked(9)}
        val pager=rememberPagerState(pageCount={pages.size})
        val animator=rememberCoroutineScope()
        HorizontalPager(pager,contentPadding=PaddingValues(horizontal=16.dp),pageSpacing=12.dp,
            modifier=Modifier.fillMaxWidth().padding(top=12.dp)){i->
            Column(verticalArrangement=Arrangement.spacedBy(5.dp)){
                for(line in pages[i].chunked(3)){
                    Row(horizontalArrangement=Arrangement.spacedBy(5.dp)){
                        for(t in line){
                            Box(Modifier.weight(1f).aspectRatio(1f).clip(RoundedCornerShape(9.dp)).clickable{play(t)}){
                                Crossfade(t,animationSpec=tween(240),label="Recientes"){item->art(item,Modifier.fillMaxSize())}
                                Text(t.title,Modifier.align(Alignment.BottomStart).fillMaxWidth().background(
                                    Brush.verticalGradient(listOf(Color.Transparent,Color(0xE6000000))))
                                    .padding(start=8.dp,end=7.dp,top=18.dp,bottom=7.dp),
                                    maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=12.sp,fontWeight=FontWeight.Bold)
                                if(current?.id==t.id)Icon(Icons.Default.GraphicEq,"En reproducción",
                                    Modifier.padding(5.dp).background(Color.Black.copy(.68f),CircleShape).padding(4.dp).size(17.dp))
                            }
                        }
                        repeat(3-line.size){Spacer(Modifier.weight(1f))}
                    }
                }
            }
        }
        Row(Modifier.fillMaxWidth().padding(vertical=6.dp),horizontalArrangement=Arrangement.Center){
            for(i in pages.indices)Box(Modifier.clickable{animator.launch{pager.animateScrollToPage(i)}}.padding(5.dp)){
                Spacer(Modifier.size(7.dp).background(if(pager.currentPage==i)Color.White else Color.DarkGray,CircleShape))
            }
        }
    }
    @Composable private fun home(){
        val songs=remember(state){state.optJSONArray("feed").songs()}
        val mood=state.optString("mood")
        val names=state.optJSONArray("categories")
        val recent=remember(library){
            library.asSequence().filter{it.kind=="recent"}.sortedByDescending{it.stamp}
                .mapNotNull{runCatching{JSONObject(it.json).song()}.getOrNull()}
                .distinctBy{it.id}.take(27).toList()
        }
        val grid=if(mood.isBlank())recent else songs
        val title=mood.ifEmpty{"Mixes de canciones"}
        val message=state.optString("feedState","Cargando música…")
        val scroll=rememberLazyListState()
        Column{
            Row(Modifier.fillMaxWidth().padding(start=16.dp,end=8.dp,top=7.dp),verticalAlignment=Alignment.CenterVertically){
                Icon(Icons.Default.GraphicEq,null,Modifier.size(32.dp).background(accent,CircleShape).padding(5.dp))
                Text("PlayMusic",Modifier.weight(1f).padding(start=8.dp),fontSize=24.sp,letterSpacing=(-1).sp,fontWeight=FontWeight.Black)
                IconButton({js("refresh(true)")}){Icon(Icons.Default.Refresh,"Actualizar")}
                IconButton({page(1)}){Icon(Icons.Default.Search,"Buscar")}
            }
            LazyRow(contentPadding=PaddingValues(horizontal=16.dp,vertical=8.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                items(names?.length()?:0){i->
                    val name=names!!.getString(i)
                    val active=name==mood
                    val bg by animateColorAsState(if(active)Color.White else Color.White.copy(.115f),label="Ambiente")
                    Text(name,Modifier.clip(RoundedCornerShape(10.dp)).background(bg)
                        .clickable{js("mood="+(if(active)"" else name).quote()+";refresh()");scope.launch{scroll.scrollToItem(0)}}
                        .padding(14.dp,9.dp),color=if(active)Color.Black else Color.White,fontWeight=FontWeight.SemiBold,fontSize=14.sp)
                }
            }
            LazyColumn(Modifier.fillMaxSize(),state=scroll){
                if(grid.isNotEmpty())item(key="covers"){
                    key(mood){shelves(grid)}
                }else if(mood.isBlank()){
                    item{Text("Tus últimas canciones aparecerán aquí cuando las escuches.",
                        Modifier.padding(16.dp,12.dp),color=muted,fontSize=14.sp)}
                }
                if(songs.isEmpty())item{
                    if(message.startsWith("Cargando")&&grid.isEmpty())loadingTiles()
                    Text(message,Modifier.padding(16.dp),color=muted)
                    if(connected&&!message.startsWith("Cargando"))TextButton({js("refresh(true)")}){Text("Reintentar")}
                }else{

                    item{
                        Row(Modifier.fillMaxWidth().padding(16.dp,8.dp),verticalAlignment=Alignment.CenterVertically){
                            Text(title,Modifier.weight(1f),fontWeight=FontWeight.Bold,fontSize=20.sp,letterSpacing=(-.5).sp)
                            OutlinedButton({playlist(songs,0,title)},contentPadding=PaddingValues(horizontal=12.dp)){
                                Text("Reproducir todo",fontSize=12.sp)
                            }
                        }
                    }
                    items(songs){t->trackRow(t){play(t)}}
                }
            }
        }
    }
    @Composable private fun search(){
        val focus=LocalFocusManager.current
        fun submit(){
            val q=query.trim()
            if(q.isEmpty()||!connected)return
            focus.clearFocus()
            if(q.startsWith("https://")&&(q.contains("youtube.com/")||q.contains("youtu.be/")))link(q)
            else js("search("+q.quote()+")")
        }
        Column{
            heading("Buscar")
            OutlinedTextField(query,{
                query=it.take(160)
                js("typeAhead("+query.quote()+")")
            },Modifier.fillMaxWidth().padding(horizontal=16.dp),
                placeholder={Text("Canción, artista o enlace")},shape=CircleShape,singleLine=true,
                keyboardOptions=KeyboardOptions(imeAction=ImeAction.Search),
                keyboardActions=KeyboardActions(onSearch={submit()}),
                leadingIcon={IconButton({submit()}){Icon(Icons.Default.Search,"Buscar")}},
                trailingIcon={if(query.isNotEmpty())IconButton({query="";js("typeAhead('')")}){Icon(Icons.Default.Close,"Limpiar")}})
            val matching=state.optString("query")==query.trim()
            if(matching&&state.optBoolean("searching"))LinearProgressIndicator(Modifier.fillMaxWidth().padding(horizontal=24.dp,vertical=8.dp))
            val msg=if(matching)state.optString("notice")else ""
            if(msg.isNotEmpty())Text(msg,Modifier.padding(16.dp),color=muted)
            LazyColumn(contentPadding=PaddingValues(vertical=10.dp)){
                if(matching)items(state.optJSONArray("results").songs(),key={it.id}){t->trackRow(t){focus.clearFocus();play(t)}}
            }
        }
    }
    @Composable private fun collection(){
        var filter by androidx.compose.runtime.saveable.rememberSaveable{mutableIntStateOf(0)}
        val options=listOf("Favoritos","Listas","Historial")
        val kind=listOf("favorites","mix","recent")[filter]
        val entries=library.filter{it.kind==kind}
        Column{
            heading("Biblioteca")
            LazyRow(contentPadding=PaddingValues(horizontal=16.dp),horizontalArrangement=Arrangement.spacedBy(8.dp)){
                itemsIndexed(options){i,s->FilterChip(filter==i,{filter=i},{Text(s)})}
            }
            TextButton({picker.launch(arrayOf("audio/*"))},Modifier.padding(start=6.dp)){
                Icon(Icons.Default.FolderOpen,null);Text("  Abrir audio del teléfono")
            }
            key(kind){
                LazyColumn{
                    if(entries.isEmpty())item{
                        Text(listOf("Toca el corazón de una canción para guardarla.","Guarda una cola desde el reproductor.","Aquí aparecerán tus canciones recientes.")[filter],Modifier.padding(16.dp),color=muted)
                    }
                    if(kind=="mix")items(entries){entry->
                        val songs=JSONArray(entry.json).songs()
                        if(songs.isNotEmpty())Row(Modifier.fillMaxWidth().clickable{playlist(songs,0,songs.first().title);settle(2)}
                            .padding(16.dp,7.dp),verticalAlignment=Alignment.CenterVertically){
                            art(songs.first(),Modifier.size(54.dp))
                            metadata(songs.first().copy(artist="${songs.size} canciones",duration=""),Modifier.weight(1f).padding(horizontal=12.dp))
                            IconButton({scope.launch{dao.remove(kind,entry.keyId)}}){Icon(Icons.Default.Delete,"Quitar lista")}
                        }
                    }else{
                        val tracks=entries.map{JSONObject(it.json).song()}
                        itemsIndexed(tracks){i,t->trackRow(t){playlist(tracks,i,options[filter])}}
                        if(kind=="recent"&&tracks.isNotEmpty())item{
                            TextButton({scope.launch{dao.clearHistory()}}){Text("Borrar historial")}
                        }
                    }
                }
            }
        }
    }
    // 0 = principal, 1 = portada, 2 = radio. Both directions share one position.
    private var sheetPosition by mutableFloatStateOf(0f)
    private var sheetHeight=1f
    private var settlement:Job?=null
    private var gestureStart=0
    private var pullActive=false
    private fun settle(target:Int,velocity:Float=0f){
        settlement?.cancel()
        val dest=target.coerceIn(0,if(local==null)2 else 1)
        panel=dest
        settlement=scope.launch{
            animate(
                initialValue=sheetPosition,targetValue=dest.toFloat(),
                initialVelocity=velocity.coerceIn(-3f,3f),
                animationSpec=spring(dampingRatio=1f,stiffness=260f)
            ){value,_->sheetPosition=value.coerceIn(0f,2f)}
            sheetPosition=dest.toFloat()
        }
    }
    private fun beginPull(){
        settlement?.cancel()
        gestureStart=panel
        pullActive=true
    }
    private fun pull(dy:Float){
        val low=(gestureStart-1).coerceAtLeast(0)
        val high=(gestureStart+1).coerceAtMost(if(local==null)2 else 1)
        sheetPosition=(sheetPosition-dy/sheetHeight).coerceIn(low.toFloat(),high.toFloat())
    }
    private fun endPull(velocityY:Float=0f,cancel:Boolean=false){
        if(!pullActive)return
        pullActive=false
        val velocity=-velocityY/sheetHeight
        val distance=sheetPosition-gestureStart
        val step=when{
            cancel->0
            velocity>0.85f&&distance>0.02f->1
            velocity< -0.85f&&distance< -0.02f->-1
            distance>.16f->1
            distance< -.16f->-1
            else->0
        }
        settle(gestureStart+step,if(step==0)0f else velocity)
    }
    private fun Modifier.swipes(t:Song,large:Boolean)=pointerInput(t.id,large){
        val threshold=44.dp.toPx()
        var horizontal=false
        var started=false
        var x=0f
        val tracker=androidx.compose.ui.input.pointer.util.VelocityTracker()
        try{
            detectDragGestures(
                onDragStart={started=false;x=0f;tracker.resetTracking()},
                onDragCancel={if(started&&!horizontal)endPull(cancel=true);started=false},
                onDragEnd={
                    if(started&&horizontal&&local==null){
                        if(x>threshold)control("prev")
                        if(x< -threshold)control("next")
                    }else if(started)endPull(tracker.calculateVelocity().y)
                    started=false
                }
            ){change,d->
                if(!started){
                    started=true
                    horizontal=kotlin.math.abs(d.x)>kotlin.math.abs(d.y)
                    if(!horizontal)beginPull()
                }
                change.consume()
                tracker.addPosition(change.uptimeMillis,change.position)
                if(horizontal)x+=d.x else pull(d.y)
            }
        }finally{if(started&&!horizontal)endPull(cancel=true)}
    }
    private fun Modifier.layerAt(level:Int,color:Color):Modifier=fillMaxSize()
        .graphicsLayer{
            val p=sheetPosition-level
            translationY=if(p<0f)-p*size.height else -p*size.height*.065f
            clip=true
        }.background(Brush.verticalGradient(listOf(color,lerp(color,Color.Black,.72f))))
    @Composable private fun transport(big:Boolean){
        val loop=if(local==null)state.optBoolean("repeat") else fileLoop
        val multiple=local==null&&state.optJSONArray("queue").let{(it?.length()?:0)>1}
        Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceEvenly,verticalAlignment=Alignment.CenterVertically){
            if(big)IconButton({js("shuffle=!shuffle;render()")},enabled=multiple){
                Icon(Icons.Default.Shuffle,"Aleatorio",tint=if(state.optBoolean("shuffle")&&multiple)accent else LocalContentColor.current)
            }
            IconButton({control("prev")},Modifier.size(if(big)48.dp else 40.dp)){
                Icon(Icons.Default.SkipPrevious,"Anterior",Modifier.size(if(big)34.dp else 25.dp))
            }
            IconButton({control(if(playing)"pause" else "play")},Modifier.size(if(big)70.dp else 44.dp)
                .background(if(big)Color.White else Color.Transparent,CircleShape)){
                Icon(if(playing)Icons.Default.Pause else Icons.Default.PlayArrow,if(playing)"Pausar" else "Reproducir",
                    Modifier.size(if(big)43.dp else 29.dp),tint=if(big)Color.Black else Color.White)
            }
            IconButton({control("next")},Modifier.size(if(big)48.dp else 40.dp),enabled=multiple){
                Icon(Icons.Default.SkipNext,"Siguiente",Modifier.size(if(big)34.dp else 25.dp))
            }
            if(big)IconButton({
                if(local==null)js("repeat=!repeat;render()")
                else{fileLoop=!fileLoop;exo?.repeatMode=if(fileLoop)Player.REPEAT_MODE_ONE else Player.REPEAT_MODE_OFF}
            }){Icon(if(loop)Icons.Default.RepeatOne else Icons.Default.Repeat,"Repetir",tint=if(loop)accent else Color.White)}
        }
    }
    @Composable private fun mini(t:Song,color:Color){
        Column(Modifier.background(lerp(Color.Black,color,.38f)).swipes(t,false)){
            Row(Modifier.fillMaxWidth().clickable{settle(1)}.padding(start=14.dp,end=6.dp,top=8.dp,bottom=8.dp),
                verticalAlignment=Alignment.CenterVertically){
                Crossfade(t,label="Portada pequeña"){art(it,Modifier.size(46.dp))}
                metadata(t,Modifier.weight(1f).padding(horizontal=10.dp))
                Box(Modifier.width(135.dp)){transport(false)}
            }
            Box(Modifier.fillMaxWidth().height(2.dp).background(Color.White.copy(.12f))){
                Box(Modifier.fillMaxWidth((pos/total.coerceAtLeast(1f)).coerceIn(0f,1f)).fillMaxHeight().background(Color.White))
            }
        }
    }
    @Composable private fun grabber(){
        Box(Modifier.fillMaxWidth().padding(vertical=12.dp),contentAlignment=Alignment.Center){
            Spacer(Modifier.size(36.dp,4.dp).background(Color.White.copy(.32f),CircleShape))
        }
    }
    @Composable private fun full(t:Song){
        Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal=18.dp),
            horizontalAlignment=Alignment.CenterHorizontally){
            Row(Modifier.fillMaxWidth().swipes(t,true),verticalAlignment=Alignment.CenterVertically,horizontalArrangement=Arrangement.SpaceBetween){
                IconButton({settle(0)}){Icon(Icons.Default.KeyboardArrowDown,"Minimizar",Modifier.size(30.dp))}
                Icon(Icons.Default.Headphones,"Audio",Modifier.background(Color.Black.copy(.22f),CircleShape).padding(9.dp))
                IconButton({close()}){Icon(Icons.Default.Close,"Cerrar reproductor")}
            }
            BoxWithConstraints(Modifier.fillMaxWidth().padding(vertical=10.dp),contentAlignment=Alignment.Center){
                val height=androidx.compose.ui.platform.LocalConfiguration.current.screenHeightDp
                val side=minOf(maxWidth*.89f,(height*.405f).dp,420.dp)
                Crossfade(t,animationSpec=tween(260),label="Portada"){
                    art(it,Modifier.size(side).swipes(it,true))
                }
            }
            Row(Modifier.padding(vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                Column(Modifier.weight(1f)){
                    Text(t.title,maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold,fontSize=23.sp,lineHeight=26.sp)
                    Text(t.artist,maxLines=1,overflow=TextOverflow.Ellipsis,color=muted,fontSize=16.sp)
                }
                if(local==null)heart(t)
            }
            if(local==null)LazyRow(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.spacedBy(9.dp)){
                item{FilledTonalButton({js("retryStation()");settle(2)}){Icon(Icons.Default.Radio,null,Modifier.size(19.dp));Text("  Crear radio")}}
                item{FilledTonalButton({settle(2)}){Icon(Icons.Default.QueueMusic,null,Modifier.size(20.dp));Text("  Ver cola")}}
                item{FilledTonalButton({
                    val intent=Intent(Intent.ACTION_SEND).setType("text/plain").putExtra(Intent.EXTRA_TEXT,"https://music.youtube.com/watch?v="+t.id)
                    host.startActivity(Intent.createChooser(intent,"Compartir canción"))
                }){Icon(Icons.Default.Share,"Compartir")}}
            }
            val limit=total.coerceAtLeast(1f)
            Slider(pos.coerceIn(0f,limit),{dragging=true;pos=it},valueRange=0f..limit,enabled=total>0,
                onValueChangeFinished={
                    dragging=false
                    if(local==null)js("if(ready)player.seekTo("+pos+",true)")else exo?.seekTo((pos*1000).toLong())
                })
            Row(Modifier.fillMaxWidth(),horizontalArrangement=Arrangement.SpaceBetween){
                Text(time(pos),color=muted,fontSize=12.sp);Text(time(total),color=muted,fontSize=12.sp)
            }
            transport(true)
            if(local==null)Column(Modifier.fillMaxWidth().swipes(t,true).clickable{settle(2)}.padding(vertical=10.dp),horizontalAlignment=Alignment.CenterHorizontally){
                grabber()
                Text(if(state.optBoolean("loading"))"Buscando canciones…" else state.optString("source").ifBlank{"A continuación"},
                    maxLines=1,overflow=TextOverflow.Ellipsis,fontSize=14.sp,fontWeight=FontWeight.SemiBold)
            }
        }
    }
    private fun edit(id:String,steps:Int){js("editQueue("+id.quote()+","+steps+")")}
    @Composable private fun queue(t:Song,color:Color){
        val q=remember(state){state.optJSONArray("queue").songs()}
        val list=rememberLazyListState()
        val unit=with(LocalDensity.current){64.dp.toPx()}
        var moving by remember{mutableStateOf("")}
        var delta by remember{mutableFloatStateOf(0f)}
        val pullDown=remember(list){
            object:NestedScrollConnection{
                private var engaged=false
                override fun onPreScroll(available:Offset,source:NestedScrollSource):Offset{
                    if(source!=NestedScrollSource.Drag||panel!=2)return Offset.Zero
                    if(!engaged&&available.y>0&&!list.canScrollBackward){
                        beginPull();engaged=true
                    }
                    if(!engaged)return Offset.Zero
                    pull(available.y)
                    return Offset(0f,available.y)
                }
                override suspend fun onPreFling(available:Velocity):Velocity{
                    if(!engaged)return Velocity.Zero
                    engaged=false;endPull(available.y)
                    return available
                }
            }
        }
        LaunchedEffect(t.id){val i=q.indexOfFirst{it.id==t.id};if(i>=0&&i<q.size)list.animateScrollToItem(i)}
        Column(Modifier.fillMaxSize()){
            mini(t,color)
            Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(topStart=22.dp,topEnd=22.dp)).background(color.copy(.36f))){
                Box(Modifier.clickable{settle(1)}.swipes(t,true)){grabber()}
                Row(Modifier.swipes(t,true).padding(horizontal=16.dp,vertical=8.dp),verticalAlignment=Alignment.CenterVertically){
                    Column(Modifier.weight(1f)){
                        Text("Reproduciendo desde",color=muted,fontSize=13.sp)
                        Text(if(state.optBoolean("loading"))"Buscando canciones…" else state.optString("source").ifBlank{"Cola de reproducción"},
                            maxLines=2,overflow=TextOverflow.Ellipsis,fontWeight=FontWeight.Bold)
                    }
                    if(q.size>1){
                        val json=q.json()
                        val saved=library.any{it.kind=="mix"&&it.json==json}
                        FilledTonalButton({scope.launch{dao.put(Entry("mix",q.first().id,json))}},enabled=!saved){
                            Icon(Icons.Default.PlaylistAdd,null);Text(if(saved)" Guardada" else " Guardar")
                        }
                    }
                }
                Row(Modifier.fillMaxWidth().padding(horizontal=10.dp),verticalAlignment=Alignment.CenterVertically){
                    if(q.size<=1&&!state.optBoolean("loading")){
                        TextButton({js("retryStation()")}){Text("Reintentar")}
                    }
                    TextButton({openRadio(t)}){
                        Icon(Icons.Default.OpenInNew,null,Modifier.size(16.dp))
                        Text("  Radio en YouTube Music",fontSize=13.sp)
                    }
                }
                LazyColumn(Modifier.fillMaxSize().nestedScroll(pullDown),state=list){
                    itemsIndexed(q,key={_,s->s.id}){i,s->
                        val active=t.id==s.id
                        val tile=if(active)Color.White.copy(.105f)else Color.Transparent
                        Row(Modifier.animateItemPlacement().fillMaxWidth().height(64.dp)
                            .graphicsLayer{translationY=if(moving==s.id)delta else 0f}
                            .background(if(moving==s.id)color else tile).padding(start=14.dp),
                            verticalAlignment=Alignment.CenterVertically){
                            Row(Modifier.weight(1f).clickable{js("jumpTo("+s.id.quote()+")")},verticalAlignment=Alignment.CenterVertically){
                                art(s,Modifier.size(46.dp))
                                metadata(s,Modifier.weight(1f).padding(horizontal=10.dp))
                            }
                            if(active)Icon(Icons.Default.GraphicEq,"Actual",Modifier.size(32.dp))
                            else IconButton({edit(s.id,0)},Modifier.size(36.dp)){Icon(Icons.Default.Close,"Quitar de la cola",Modifier.size(17.dp),tint=muted)}
                            Icon(Icons.Default.DragHandle,"Mover canción",Modifier.size(48.dp)
                                .semantics{customActions=listOf(
                                    CustomAccessibilityAction("Subir"){edit(s.id,-1);true},
                                    CustomAccessibilityAction("Bajar"){edit(s.id,1);true})}
                                .pointerInput(s.id,i,q.size){
                                    detectVerticalDragGestures(
                                        onDragStart={moving=s.id;delta=0f},
                                        onDragCancel={moving="";delta=0f},
                                        onDragEnd={
                                            val shift=kotlin.math.round(delta/unit).toInt().coerceIn(-i,q.lastIndex-i)
                                            if(shift!=0)edit(s.id,shift)
                                            moving="";delta=0f
                                        }
                                    ){change,distance->
                                        change.consume()
                                        delta=(delta+distance).coerceIn(-i*unit,(q.lastIndex-i)*unit)
                                    }
                                }.padding(12.dp))
                        }
                    }
                }
            }
        }
    }
    @Composable private fun navigation(){
        Row(Modifier.fillMaxWidth().background(Color.Black).padding(vertical=3.dp)){
            tabs.forEachIndexed{i,name->
                Column(Modifier.weight(1f).clickable{page(i)}.padding(vertical=7.dp),horizontalAlignment=Alignment.CenterHorizontally){
                    val tint=if(i==screen)Color.White else muted
                    Icon(listOf(Icons.Default.Home,Icons.Default.Search,Icons.Default.LibraryMusic)[i],null,tint=tint)
                    Text(name,fontSize=12.sp,color=tint,fontWeight=if(i==screen)FontWeight.Bold else FontWeight.Normal)
                }
            }
        }
    }
    @Composable private fun App(){
        MaterialTheme(colorScheme=darkColorScheme(primary=Color.White,secondaryContainer=Color.White.copy(.13f),onSecondaryContainer=Color.White)){
            val t=current
            val holder=rememberSaveableStateHolder()
            var base by remember{mutableStateOf(dusk)}
            val color by animateColorAsState(base,tween(480),label="Color de portada")
            LaunchedEffect(panel,t==null){
                if(t==null){settlement?.cancel();sheetPosition=0f;pullActive=false}
                else if(!pullActive&&settlement?.isActive!=true&&sheetPosition!=panel.toFloat())settle(panel)
            }
            val background by animateColorAsState(if(panel==0)dusk else color,tween(300),label="Barra")
            SideEffect{host.window.statusBarColor=background.toArgb()}
            LaunchedEffect(t?.id){base=if(t==null)dusk else tone(t)}
            LaunchedEffect(t?.id,playing,panel){
                while(isActive&&t!=null){
                    updatePosition()
                    if(!playing)break
                    delay(if(panel==1)700L else 2000L)
                }
            }
            BackHandler{
                when{
                    panel>0->settle(panel-1)
                    screen!=0->page(0)
                    state.optString("mood").isNotEmpty()->js("mood='';refresh()")
                    else->host.moveTaskToBack(true)
                }
            }
            val showPlayer by remember{derivedStateOf{sheetPosition>0f||panel>0}}
            val showQueue by remember{derivedStateOf{sheetPosition>1f||panel==2}}
            Surface(Modifier.fillMaxSize(),color=Color.Black,contentColor=Color.White){
                Box(Modifier.fillMaxSize().onSizeChanged{sheetHeight=it.height.coerceAtLeast(1).toFloat()}){
                    Column(Modifier.fillMaxSize().background(Brush.verticalGradient(listOf(dusk,Color(0xFF0D1113),Color.Black,Color.Black)))){
                        Box(Modifier.weight(1f).fillMaxWidth()){
                            Crossfade(screen,animationSpec=tween(160),label="Pestaña"){index->
                                holder.SaveableStateProvider(index){
                                    when(index){0->home();1->search();else->collection()}
                                }
                            }
                        }
                        if(t!=null)mini(t,color)
                        navigation()
                    }
                    if(t!=null&&showPlayer){
                        Box(Modifier.layerAt(1,color)){full(t)}
                    }
                    if(t!=null&&showQueue&&local==null){
                        Box(Modifier.layerAt(2,lerp(color,Color.Black,.55f))){queue(t,color)}
                    }
                    val msg=if(local!=null)error else state.optString("message")
                    AnimatedVisibility(msg.isNotBlank(),modifier=Modifier.align(Alignment.TopCenter).padding(top=52.dp)){
                        Text(msg,Modifier.background(Color.Black.copy(.88f),RoundedCornerShape(14.dp)).padding(10.dp),color=muted,fontSize=13.sp)
                    }
                }
            }
        }
    }
}
