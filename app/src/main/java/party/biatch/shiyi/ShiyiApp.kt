package party.biatch.shiyi

import android.app.Application

class ShiyiApp : Application() {
    /** 手动依赖注入容器；集成阶段在这里组装各层实现。 */
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
    }
}

class AppContainer(val app: Application)
