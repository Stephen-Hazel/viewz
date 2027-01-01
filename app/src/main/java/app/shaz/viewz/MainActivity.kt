// MainActivity.kt - viewz: slideshow of the jpgs n mp4s in Movies/viewz.
// opens on the list (shuf n sec up top).  tap a row to play full screen
// from there.  a jpg stays up sec seconds, an mp4 plays to its end.
// full screen taps: middle third = back to the list, right third = next
// jpg / video +1 sec, left third = prev jpg / video -1 sec.
// files that finish go in done.txt n get left out on the next start

package app.shaz.viewz

import android.annotation.SuppressLint
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.SurfaceTexture
import android.media.MediaPlayer
import android.net.Uri
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.text.Editable
import android.text.TextWatcher
import android.util.Log
import android.view.MotionEvent
import android.view.Surface
import android.view.TextureView
import android.view.View
import android.view.ViewGroup
import android.view.WindowManager
import android.widget.ArrayAdapter
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ListView
import android.widget.TextView
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

const val DEF_SEC  = 5
const val JUMP_MS  = 1000
const val DONE     = "done.txt"

fun isPic (rel: String): Boolean
{  val r = rel.lowercase ()
   return r.endsWith (".jpg") || r.endsWith (".jpeg")
}

fun isVid (rel: String): Boolean  { return rel.lowercase ().endsWith (".mp4") }

class MainActivity : AppCompatActivity ()
{  private lateinit var loList: LinearLayout
   private lateinit var cbShuf: CheckBox
   private lateinit var edSec:  EditText
   private lateinit var lst:    ListView
   private lateinit var msg:    TextView
   private lateinit var viewer: FrameLayout
   private lateinit var img:    ImageView
   private lateinit var vid:    TextureView

   private val prf     by lazy { getSharedPreferences ("prf", MODE_PRIVATE) }
   private val handler = Handler (Looper.getMainLooper ())
   private val picDone = Runnable { finished () }

   private var store:   Store? = null
   private var all   = listOf<String> ()      // this run's files, sorted
   private var list  = listOf<String> ()      // play order
   private val doneNow = HashSet<String> ()   // finished this run (dimmed)
   private var pos   = 0
   private var gen   = 0                      // bumps each show - stale
                                              // callbacks check it
   private var playing  = false               // full screen (vs the list)
   private var player:  MediaPlayer? = null
   private var prepared = false
   private var surface: Surface? = null
   private var vidW  = 0
   private var vidH  = 0
   private var paused   = true
   private var picReady = false               // jpg up, timer wanted
   private lateinit var adapter: ArrayAdapter<String>

   private val pick = registerForActivityResult (
      ActivityResultContracts.OpenDocumentTree ()) { u: Uri? ->
      if (u == null)  showMsg ("pick the Movies/viewz folder")
      else {
         Store.keep (this, u)
         store = Store (this, u)
         load ()
      }
   }

   private val back = object : OnBackPressedCallback (false) {
      override fun handleOnBackPressed ()  { stopPlay () }
   }


   override fun onCreate (savedInstanceState: Bundle?)
   {  super.onCreate (savedInstanceState)
      setContentView (R.layout.activity_main)
      window.addFlags (WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      loList = findViewById (R.id.lo_list)
      cbShuf = findViewById (R.id.cbShuf)
      edSec  = findViewById (R.id.edSec)
      lst    = findViewById (R.id.lst)
      msg    = findViewById (R.id.msg)
      viewer = findViewById (R.id.viewer)
      img    = findViewById (R.id.img)
      vid    = findViewById (R.id.vid)
      onBackPressedDispatcher.addCallback (this, back)

      cbShuf.isChecked = prf.getBoolean ("shuf", false)
      edSec.setText (prf.getInt ("sec", DEF_SEC).toString ())
      cbShuf.setOnCheckedChangeListener { _, on ->
         prf.edit ().putBoolean ("shuf", on).apply ()
         reOrder ()
      }
      edSec.addTextChangedListener (object : TextWatcher {
         override fun beforeTextChanged (s: CharSequence?, a: Int, b: Int,
                                         c: Int) {}
         override fun onTextChanged (s: CharSequence?, a: Int, b: Int,
                                     c: Int) {}
         override fun afterTextChanged (e: Editable?)
         {  prf.edit ().putInt ("sec", sec ()).apply ()  }
      })

      adapter = object : ArrayAdapter<String> (
                   this, android.R.layout.simple_list_item_1) {
         override fun getView (i: Int, cv: View?, p: ViewGroup): View
         {  val v = super.getView (i, cv, p)
            val rel = getItem (i) ?: ""
            v.alpha = if (rel in doneNow)  0.4f  else  1f
            v.setBackgroundColor (if (i == pos)  0x40F5A03A
                                  else           Color.TRANSPARENT)
            return v
         }
      }
      lst.adapter = adapter
      lst.setOnItemClickListener { _, _, i, _ ->  pos = i;  startPlay () }

      vid.surfaceTextureListener = object : TextureView.SurfaceTextureListener {
         override fun onSurfaceTextureAvailable (st: SurfaceTexture,
                                                 w: Int, h: Int)
         {  surface = Surface (st)
            player?.setSurface (surface)
         }
         override fun onSurfaceTextureSizeChanged (st: SurfaceTexture,
                                                   w: Int, h: Int) {}
         override fun onSurfaceTextureDestroyed (st: SurfaceTexture): Boolean
         {  player?.setSurface (null)
            surface?.release ()
            surface = null
            return true
         }
         override fun onSurfaceTextureUpdated (st: SurfaceTexture) {}
      }
      viewer.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ ->
         fitVid ()
      }
      viewer.setOnTouchListener (tapper)

      store = Store.saved (this)
      if (store == null) {
         Store.make ()
         showMsg ("pick the Movies/viewz folder")
         pick.launch (Store.HINT)
      }
      else  load ()
   }

   @SuppressLint ("ClickableViewAccessibility")
   private val tapper = View.OnTouchListener { v, ev ->
      if (ev.action == MotionEvent.ACTION_UP) {
         val third = v.width / 3f
         if      (ev.x < third)      jump (-1)
         else if (ev.x > 2 * third)  jump (1)
         else                        stopPlay ()
      }
      true
   }

   override fun onWindowFocusChanged (hasFocus: Boolean)
   {  super.onWindowFocusChanged (hasFocus)
      if (hasFocus && playing)  bars (false)
   }

   override fun onResume ()
   {  super.onResume ()
      paused = false
      if (! playing)  return
      if (prepared)  player?.start ()
      if (picReady)  startTimer ()
   }

   override fun onPause ()
   {  super.onPause ()
      paused = true
      handler.removeCallbacks (picDone)
      player?.let { if (prepared && it.isPlaying)  it.pause () }
   }

   override fun onDestroy ()
   {  super.onDestroy ()
      dropPlayer ()
   }


   private fun bars (show: Boolean)
   // full screen hides the system bars - swipe from an edge for them
   {  WindowCompat.setDecorFitsSystemWindows (window, show)
      val c = WindowInsetsControllerCompat (window, window.decorView)
      c.systemBarsBehavior =
         WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      if (show)  c.show (WindowInsetsCompat.Type.systemBars ())
      else       c.hide (WindowInsetsCompat.Type.systemBars ())
   }

   private fun sec (): Int
   // empty or 0 = the default
   {  val n = edSec.text.toString ().toIntOrNull () ?: 0
      return if (n > 0)  n  else  DEF_SEC
   }

   private fun showMsg (s: String)
   {  msg.text = s
      msg.visibility = View.VISIBLE
   }

   private fun load ()
   // scan n read done.txt off the main thread.  done files sit out this
   // run - unless they're all done, then it's a fresh round
   {  val st = store ?: return
      showMsg ("loading…")
      Thread {
         val got  = st.scan ().filter { isPic (it) || isVid (it) }.sorted ()
         val done = (st.readText (DONE) ?: "").lines ()
                       .map { it.trim () }.filter { it.isNotEmpty () }
                       .toSet ()
         var left = got.filter { it !in done }
         if (left.isEmpty () && got.isNotEmpty ()) {
            st.writeText (DONE, "")
            left = got
         }
         runOnUiThread {
            all = left
            if (all.isEmpty ())
               showMsg ("no jpg/mp4 files in Movies/viewz")
            else
               msg.visibility = View.GONE
            reOrder ()
         }
      }.start ()
   }

   private fun reOrder ()
   {  list = if (cbShuf.isChecked)  all.shuffled ()  else  all
      pos  = 0
      adapter.clear ()
      adapter.addAll (list)
      lst.setSelection (0)
   }

   private fun startPlay ()
   {  if (list.isEmpty ())  return
      playing = true
      back.isEnabled = true
      loList.visibility = View.GONE
      viewer.visibility = View.VISIBLE
      bars (false)
      show ()
   }

   private fun stopPlay ()
   // back to the list, sitting on the current row
   {  gen++
      playing = false
      back.isEnabled = false
      handler.removeCallbacks (picDone)
      picReady = false
      dropPlayer ()
      img.setImageDrawable (null)
      vid.visibility = View.GONE
      viewer.visibility = View.GONE
      loList.visibility = View.VISIBLE
      bars (true)
      adapter.notifyDataSetChanged ()
      lst.setSelection (maxOf (0, pos - 2))
   }

   private fun step (d: Int)
   {  if (list.isEmpty ())  return
      pos = (pos + d + list.size) % list.size
      show ()
   }

   private fun jump (d: Int)
   // right/left tap: a video moves a sec (off either end = next/prev file),
   // a jpg just goes to the next/prev file
   {  val mp = player
      if (mp == null || ! prepared)  { step (d);  return }
      val to = mp.currentPosition + d * JUMP_MS
      if (to < 0 || to >= mp.duration)  step (d)
      else  mp.seekTo (to.toLong (), MediaPlayer.SEEK_CLOSEST)
   }

   private fun finished ()
   // the jpg sat its full sec or the video hit its end - it's done
   {  if (list.isEmpty ())  return
      val rel = list [pos]
      val st  = store
      if (doneNow.add (rel) && st != null) {
         if (doneNow.containsAll (list)) {
         // whole round done - next start begins a new one
            doneNow.clear ()
            Thread { st.writeText (DONE, "") }.start ()
         }
         else  Thread { st.writeText (DONE, "$rel\n", true) }.start ()
      }
      step (1)
   }

   private fun dropPlayer ()
   {  player?.release ()
      player   = null
      prepared = false
   }

   private fun show ()
   // put up list [pos] - whatever was up before goes away
   {  gen++
      handler.removeCallbacks (picDone)
      picReady = false
      dropPlayer ()
      val rel = list [pos]
      val u   = store?.uri (rel)
      if (u == null)  { skip (gen);  return }
      if (isPic (rel))  showPic (u)
      else              showVid (u)
   }

   private fun skip (g: Int)
   // this one wouldn't open - go on to the next (unless we moved already)
   {  if (g != gen)  return
      Log.w ("viewz", "skip ${list [pos]}")
      if (list.size > 1)  handler.post { if (g == gen)  step (1) }
   }

   private fun showPic (u: Uri)
   {  vid.visibility = View.GONE
      val g  = gen
      val vw = maxOf (viewer.width,  1)
      val vh = maxOf (viewer.height, 1)
      Thread {
         val bm = try {
            ImageDecoder.decodeBitmap (
               ImageDecoder.createSource (contentResolver, u)) { d, info, _ ->
            // shrink big ones to about screen size - fitCenter grows
            // the small ones to fill it
               val w = info.size.width
               val h = info.size.height
               val s = maxOf (vw, vh).toFloat () / maxOf (w, h)
               if (s < 1f)
                  d.setTargetSize (maxOf (1, (w * s).toInt ()),
                                   maxOf (1, (h * s).toInt ()))
            }
         }
         catch (e: Exception) { Log.w ("viewz", "pic $u: $e");  null }
         runOnUiThread {
            if (g != gen)  return@runOnUiThread
            if (bm == null)  { skip (g);  return@runOnUiThread }
            img.setImageBitmap (bm)
            picReady = true
            if (! paused)  startTimer ()
         }
      }.start ()
   }

   private fun startTimer ()
   {  handler.removeCallbacks (picDone)
      handler.postDelayed (picDone, sec () * 1000L)
   }

   private fun showVid (u: Uri)
   {  val g = gen
      vidW = 0
      vidH = 0
      vid.visibility = View.VISIBLE
      val mp = MediaPlayer ()
      player = mp
      try {
         mp.setDataSource (this, u)
         surface?.let { mp.setSurface (it) }
         mp.setOnVideoSizeChangedListener { _, w, h ->
            if (g == gen)  { vidW = w;  vidH = h;  fitVid () }
         }
         mp.setOnPreparedListener {
            if (g != gen)  return@setOnPreparedListener
            prepared = true
            img.setImageDrawable (null)
            if (! paused)  it.start ()
         }
         mp.setOnCompletionListener { if (g == gen)  finished () }
         mp.setOnErrorListener { _, what, extra ->
            Log.w ("viewz", "vid $u: $what $extra")
            dropPlayer ()
            skip (g)
            true
         }
         mp.prepareAsync ()
      }
      catch (e: Exception) {
         Log.w ("viewz", "vid $u: $e")
         dropPlayer ()
         skip (g)
      }
   }

   private fun fitVid ()
   // size the TextureView to the video's shape, as big as fits
   {  if (vidW <= 0 || vidH <= 0)  return
      val vw = viewer.width
      val vh = viewer.height
      if (vw <= 0 || vh <= 0)  return
      val s  = minOf (vw.toFloat () / vidW, vh.toFloat () / vidH)
      val w  = (vidW * s).toInt ()
      val h  = (vidH * s).toInt ()
      val lp = vid.layoutParams as FrameLayout.LayoutParams
      if (lp.width == w && lp.height == h)  return
      lp.width  = w
      lp.height = h
      vid.layoutParams = lp
   }
}
