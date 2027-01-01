// MainActivity.kt - viewz: slideshow of the jpgs n mp4s in Movies/viewz.
// a jpg stays up sec seconds, an mp4 plays to its end.  tap the right half
// for next, left half for previous.  top bar is just shuf n sec

package app.shaz.viewz

import android.annotation.SuppressLint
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
import android.view.WindowManager
import android.widget.CheckBox
import android.widget.EditText
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.TextView
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat

const val DEF_SEC = 5

fun isPic (rel: String): Boolean
{  val r = rel.lowercase ()
   return r.endsWith (".jpg") || r.endsWith (".jpeg")
}

fun isVid (rel: String): Boolean  { return rel.lowercase ().endsWith (".mp4") }

class MainActivity : AppCompatActivity ()
{  private lateinit var cbShuf: CheckBox
   private lateinit var edSec:  EditText
   private lateinit var viewer: FrameLayout
   private lateinit var img:    ImageView
   private lateinit var vid:    TextureView
   private lateinit var msg:    TextView

   private val prf     by lazy { getSharedPreferences ("prf", MODE_PRIVATE) }
   private val handler = Handler (Looper.getMainLooper ())
   private val nextRun = Runnable { step (1) }

   private var store:   Store? = null
   private var all   = listOf<String> ()      // every file, sorted
   private var list  = listOf<String> ()      // play order
   private var pos   = 0
   private var gen   = 0                      // bumps each show - stale
                                              // callbacks check it
   private var player:  MediaPlayer? = null
   private var surface: Surface? = null
   private var vidW  = 0
   private var vidH  = 0
   private var paused   = true
   private var picReady = false               // jpg up, timer wanted

   private val pick = registerForActivityResult (
      ActivityResultContracts.OpenDocumentTree ()) { u: Uri? ->
      if (u == null)  showMsg ("pick the Movies/viewz folder")
      else {
         Store.keep (this, u)
         store = Store (this, u)
         load ()
      }
   }


   override fun onCreate (savedInstanceState: Bundle?)
   {  super.onCreate (savedInstanceState)
      setContentView (R.layout.activity_main)
      window.addFlags (WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      cbShuf = findViewById (R.id.cbShuf)
      edSec  = findViewById (R.id.edSec)
      viewer = findViewById (R.id.viewer)
      img    = findViewById (R.id.img)
      vid    = findViewById (R.id.vid)
      msg    = findViewById (R.id.msg)
      hideBars ()

      cbShuf.isChecked = prf.getBoolean ("shuf", false)
      val s = prf.getInt ("sec", DEF_SEC)
      edSec.setText (s.toString ())
      cbShuf.setOnCheckedChangeListener { _, on ->
         prf.edit ().putBoolean ("shuf", on).apply ()
         reOrder ()
         show ()
      }
      edSec.addTextChangedListener (object : TextWatcher {
         override fun beforeTextChanged (s: CharSequence?, a: Int, b: Int,
                                         c: Int) {}
         override fun onTextChanged (s: CharSequence?, a: Int, b: Int,
                                     c: Int) {}
         override fun afterTextChanged (e: Editable?)
         {  prf.edit ().putInt ("sec", sec ()).apply ()  }
      })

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
      if (ev.action == MotionEvent.ACTION_UP)
         step (if (ev.x > v.width / 2f)  1  else  -1)
      true
   }

   override fun onWindowFocusChanged (hasFocus: Boolean)
   {  super.onWindowFocusChanged (hasFocus)
      if (hasFocus)  hideBars ()
   }

   override fun onResume ()
   {  super.onResume ()
      paused = false
      player?.start ()
      if (picReady)  startTimer ()
   }

   override fun onPause ()
   {  super.onPause ()
      paused = true
      handler.removeCallbacks (nextRun)
      player?.let { if (it.isPlaying)  it.pause () }
   }

   override fun onDestroy ()
   {  super.onDestroy ()
      dropPlayer ()
   }


   private fun hideBars ()
   // fullscreen - swipe from an edge to get the system bars back a bit
   {  WindowCompat.setDecorFitsSystemWindows (window, false)
      val c = WindowInsetsControllerCompat (window, window.decorView)
      c.systemBarsBehavior =
         WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
      c.hide (WindowInsetsCompat.Type.systemBars ())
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
   // scan off the main thread, then start at the top
   {  val st = store ?: return
      showMsg ("loading…")
      Thread {
         val got = st.scan ().filter { isPic (it) || isVid (it) }.sorted ()
         runOnUiThread {
            all = got
            reOrder ()
            show ()
         }
      }.start ()
   }

   private fun reOrder ()
   {  list = if (cbShuf.isChecked)  all.shuffled ()  else  all
      pos  = 0
   }

   private fun step (d: Int)
   {  if (list.isEmpty ())  return
      pos = (pos + d + list.size) % list.size
      show ()
   }

   private fun dropPlayer ()
   {  player?.release ()
      player = null
   }

   private fun show ()
   // put up list [pos] - whatever was up before goes away
   {  gen++
      handler.removeCallbacks (nextRun)
      picReady = false
      dropPlayer ()
      if (list.isEmpty ()) {
         img.setImageDrawable (null)
         vid.visibility = View.GONE
         showMsg ("no jpg/mp4 files in Movies/viewz")
         return
      }
      msg.visibility = View.GONE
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
   {  handler.removeCallbacks (nextRun)
      handler.postDelayed (nextRun, sec () * 1000L)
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
            img.setImageDrawable (null)
            if (! paused)  it.start ()
         }
         mp.setOnCompletionListener { if (g == gen)  step (1) }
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
