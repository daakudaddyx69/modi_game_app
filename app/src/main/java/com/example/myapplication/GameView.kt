package com.example.myapplication

import android.content.Context
import android.content.SharedPreferences
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.media.AudioAttributes
import android.media.MediaPlayer
import android.media.SoundPool
import android.util.AttributeSet
import android.view.MotionEvent
import android.view.SurfaceHolder
import android.view.SurfaceView
import kotlin.random.Random

class GameView(context: Context, attrs: AttributeSet? = null) :
    SurfaceView(context, attrs), SurfaceHolder.Callback, Runnable {

    companion object {
        private const val PREFS_NAME = "dino_prefs"
        private const val KEY_HIGH_SCORE = "high_score"
    }

    private val prefs: SharedPreferences =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)

    private var thread: Thread? = null
    private var running = false

    private var canvasWidth = 0
    private var canvasHeight = 0

    // Player (Modi)
    private val dinoWidth = 140f
    private val dinoHeight = 140f
    private var dinoX = 150f
    private var dinoY = 0f
    private var dinoVy = 0f
    private val gravity = 2000f
    private val jumpVelocity = -1500f
    private var onGround = true
    private var groundY = 0f

    // Bitmaps
    private var dinoBitmap: Bitmap? = null
    private var dinoScaled: Bitmap? = null
    private val obstacleImages = mutableListOf<Bitmap>()

    private data class Obstacle(var x: Float, val w: Float, val h: Float, val bmp: Bitmap?)
    private val obstacles = mutableListOf<Obstacle>()

    private var obstacleTimer = 0f
    private val spawnRange = 1.7f..2.5f
    private var nextSpawn = 2f
    private val baseObstacleSpeed = 600f

    private var lastTime = System.nanoTime()

    // Votes
    private var score = 0
    private var scoreTimer = 0f
    private var highScore = prefs.getInt(KEY_HIGH_SCORE, 0)

    private var gameOver = false

    // Audio
    private var bgmPlayer: MediaPlayer? = null
    private var soundPool: SoundPool? = null
    private var crashSoundId = 0
    private var crashStreamId = 0 // <<-- store playing stream id so we can stop it

    private val bgPaint = Paint().apply { color = Color.WHITE }
    private val textPaint = Paint().apply {
        color = Color.BLACK
        textSize = 48f
        isAntiAlias = true
    }

    init {
        holder.addCallback(this)
        isFocusable = true

        // Load player image
        try { dinoBitmap = BitmapFactory.decodeResource(resources, R.drawable.modi) }
        catch (_: Exception) {}

        // Load obstacle images
        try { obstacleImages.add(BitmapFactory.decodeResource(resources, R.drawable.ob1)) } catch (_: Exception) {}
        try { obstacleImages.add(BitmapFactory.decodeResource(resources, R.drawable.ob2)) } catch (_: Exception) {}

        // SoundPool for crash sound
        try {
            val attrs = AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_GAME)
                .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                .build()

            soundPool = SoundPool.Builder()
                .setAudioAttributes(attrs)
                .setMaxStreams(1)
                .build()

            crashSoundId = soundPool?.load(context, R.raw.crash, 1) ?: 0
        } catch (_: Exception) {
            soundPool = null
            crashSoundId = 0
        }
    }

    override fun surfaceCreated(holder: SurfaceHolder) {
        running = true
        thread = Thread(this)
        thread?.start()

        // Lazily create & start background music (single instance)
        try {
            if (bgmPlayer == null) {
                bgmPlayer = MediaPlayer.create(context, R.raw.bgm)
                bgmPlayer?.isLooping = true
                bgmPlayer?.setVolume(0.6f, 0.6f)
            }
            if (bgmPlayer?.isPlaying == false) {
                bgmPlayer?.start()
            }
        } catch (_: Exception) {}
    }

    override fun surfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
        canvasWidth = width
        canvasHeight = height

        groundY = canvasHeight * 0.8f
        dinoY = groundY - dinoHeight

        dinoBitmap?.let {
            try { dinoScaled = Bitmap.createScaledBitmap(it, dinoWidth.toInt(), dinoHeight.toInt(), true) }
            catch (_: Exception) { dinoScaled = null }
        }

        resetGame()
    }

    override fun surfaceDestroyed(holder: SurfaceHolder) {
        running = false
        try { thread?.join() } catch (_: Exception) {}

        // Stop & release background music
        try {
            bgmPlayer?.let { mp ->
                if (mp.isPlaying) mp.stop()
                mp.release()
            }
        } catch (_: Exception) {}
        bgmPlayer = null

        // Stop any playing crash stream and release SoundPool
        try {
            if (crashStreamId != 0) {
                soundPool?.stop(crashStreamId)
                crashStreamId = 0
            }
        } catch (_: Exception) {}
        try { soundPool?.release() } catch (_: Exception) {}
        soundPool = null
        crashSoundId = 0

        // Recycle bitmaps
        dinoScaled?.recycle(); dinoScaled = null
        dinoBitmap?.recycle(); dinoBitmap = null

        for (img in obstacleImages) {
            try { img.recycle() } catch (_: Exception) {}
        }
        obstacleImages.clear()
    }

    private fun resetGame() {
        // Stop crash sound immediately (if still playing) so new run is clean
        try {
            if (crashStreamId != 0) {
                soundPool?.stop(crashStreamId)
                crashStreamId = 0
            }
        } catch (_: Exception) {}

        obstacles.forEach { it.bmp?.recycle() }
        obstacles.clear()

        dinoVy = 0f
        score = 0
        scoreTimer = 0f
        gameOver = false
        nextSpawn = 2f

        try {
            if (bgmPlayer != null && bgmPlayer?.isPlaying == false) bgmPlayer?.start()
        } catch (_: Exception) {}
    }

    override fun run() {
        while (running) {
            val now = System.nanoTime()
            val dt = (now - lastTime) / 1_000_000_000f
            lastTime = now

            update(dt)
            drawFrame()

            try { Thread.sleep(16) } catch (_: InterruptedException) {}
        }
    }

    private fun update(dt: Float) {
        if (gameOver) return

        // Player physics
        dinoVy += gravity * dt
        dinoY += dinoVy * dt

        if (dinoY >= groundY - dinoHeight) {
            dinoY = groundY - dinoHeight
            dinoVy = 0f
            onGround = true
        } else onGround = false

        // Move obstacles
        val speed = baseObstacleSpeed + score * 3
        val move = speed * dt

        val it = obstacles.iterator()
        while (it.hasNext()) {
            val o = it.next()
            o.x -= move
            if (o.x + o.w < -100) {
                try { o.bmp?.recycle() } catch (_: Exception) {}
                it.remove()
            }
        }

        // Spawn new obstacles
        obstacleTimer += dt
        if (obstacleTimer >= nextSpawn) {
            spawnObstacle()
            obstacleTimer = 0f
            nextSpawn = Random.nextDouble(spawnRange.start.toDouble(), spawnRange.endInclusive.toDouble()).toFloat()
        }

        // Votes (time-based)
        scoreTimer += dt
        if (scoreTimer >= 0.1f) {
            score++
            scoreTimer = 0f
        }

        // Collision detection
        val dinoRect = RectF(dinoX, dinoY, dinoX + dinoWidth, dinoY + dinoHeight)
        for (o in obstacles) {
            val rect = RectF(o.x, groundY - o.h, o.x + o.w, groundY)
            if (RectF.intersects(dinoRect, rect)) {
                handleGameOver()
                break
            }
        }
    }

    private fun handleGameOver() {
        if (gameOver) return
        gameOver = true

        if (score > highScore) {
            highScore = score
            prefs.edit().putInt(KEY_HIGH_SCORE, highScore).apply()
        }

        // Play crash sound and save stream id so it can be stopped on reset
        try {
            if (crashSoundId != 0) {
                crashStreamId = soundPool?.play(crashSoundId, 1f, 1f, 1, 0, 1f) ?: 0
            }
        } catch (_: Exception) {}

        // Pause background music
        try {
            if (bgmPlayer?.isPlaying == true) bgmPlayer?.pause()
        } catch (_: Exception) {}
    }

    private fun spawnObstacle() {
        val w = Random.nextInt(120, 180).toFloat()
        val h = Random.nextInt(120, 180).toFloat()
        val x = canvasWidth + 50f

        val original = obstacleImages.randomOrNull()
        val scaled = original?.let {
            try { Bitmap.createScaledBitmap(it, w.toInt(), h.toInt(), true) }
            catch (_: Exception) { null }
        }

        obstacles.add(Obstacle(x, w, h, scaled))
    }

    private fun drawFrame() {
        val canvas = holder.lockCanvas() ?: return
        try {
            canvas.drawColor(Color.WHITE)

            // Ground
            canvas.drawLine(0f, groundY, canvasWidth.toFloat(), groundY,
                Paint().apply { color = Color.BLACK })

            // Player
            dinoScaled?.let { canvas.drawBitmap(it, dinoX, dinoY, null) }

            // Obstacles
            for (o in obstacles) {
                if (o.bmp != null) canvas.drawBitmap(o.bmp!!, o.x, groundY - o.h, null)
            }

            // Votes
            canvas.drawText("Votes: $score", 30f, 60f, textPaint)

            val high = "Highest Votes: $highScore"
            canvas.drawText(
                high,
                canvasWidth.toFloat() - textPaint.measureText(high) - 30f,
                60f,
                textPaint
            )

            // Game Over
            if (gameOver) {
                val gm = "GAME OVER"
                canvas.drawText(
                    gm,
                    (canvasWidth - textPaint.measureText(gm)) / 2f,
                    canvasHeight / 2f,
                    textPaint
                )

                val tap = "Tap to Restart"
                canvas.drawText(
                    tap,
                    (canvasWidth - textPaint.measureText(tap)) / 2f,
                    canvasHeight / 2f + 70f,
                    textPaint
                )
            }
        } finally {
            holder.unlockCanvasAndPost(canvas)
        }
    }

    override fun onTouchEvent(event: MotionEvent): Boolean {
        if (event.action == MotionEvent.ACTION_DOWN) {
            if (gameOver) resetGame()
            else if (onGround) {
                dinoVy = jumpVelocity
                onGround = false
            }
        }
        return true
    }
}
