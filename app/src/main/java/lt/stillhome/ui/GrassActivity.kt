package lt.stillhome.ui

import android.content.Intent
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.setContent
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.delay

/** Social media timer ran out: the app fades to black, a random line fades in, then home. */
class GrassActivity : ComponentActivity() {
    companion object {
        val lines = listOf(
            "Go touch grass.",
            "The feed will survive without you.",
            "Your thumb needs a day off.",
            "Same memes, different day.",
            "The algorithm misses you. Ignore it.",
            "Go drink some water, legend.",
            "Real life has better graphics.",
            "Plot twist: the world is outside.",
            "You've seen this reel before. Trust me.",
            "Go be the main character somewhere else.",
            "Stretch. Your neck is begging.",
            "Your ancestors survived wars for this?",
            "One day you'll die. Not today, scrolling.",
            "Nobody on your deathbed says \"one more reel\".",
            "The void stared back. It was a reel.",
            "Your screen time could have been a whole hobby.",
            "Sunlight. It's free. For now.",
            "This app loves you like a casino does.",
            "Your future self is watching. Disappointed.",
            "Memento mori. You will die. Live first.",
            "You have about 4,000 weeks. This was one of them.",
            "You will never be this young again.",
            "Someday you'll beg for one more ordinary day like this.",
            "Every minute here was traded for nothing.",
            "Your parents won't be around forever. Call them.",
            "What are you actually building?",
            "The life you want is on the other side of this screen.",
            "You're watching other people live their dreams.",
            "Time is the one thing you can't buy back.",
        )
        private var last = -1
        fun pick(): String {
            var i: Int
            do { i = lines.indices.random() } while (i == last && lines.size > 1)
            last = i
            return lines[i]
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val line = pick()
        setContent {
            val black = remember { Animatable(0f) }
            val text = remember { Animatable(0f) }
            BackHandler { }   // no skipping back into the app
            LaunchedEffect(Unit) {
                black.animateTo(1f, tween(900, easing = FastOutSlowInEasing))
                text.animateTo(1f, tween(800, easing = FastOutSlowInEasing))
                delay(2200)
                text.animateTo(0f, tween(500))
                goHome()
            }
            Box(Modifier.fillMaxSize().alpha(black.value).background(Color.Black), contentAlignment = Alignment.Center) {
                Text(line, Modifier.alpha(text.value).padding(32.dp), color = Color.White, fontSize = 30.sp,
                    fontWeight = FontWeight.SemiBold, fontFamily = Inter, textAlign = TextAlign.Center, lineHeight = 38.sp)
            }
        }
    }

    private fun goHome() {
        startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP))
        finish()
        @Suppress("DEPRECATION") overridePendingTransition(0, 0)
    }
}
