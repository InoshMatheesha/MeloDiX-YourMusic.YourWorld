package io.github.inoshmatheesha.melodix.sync

import android.content.Context
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import io.github.inoshmatheesha.melodix.BuildConfig
import io.github.inoshmatheesha.melodix.core.data.sync.CloudSetup
import io.github.inoshmatheesha.melodix.core.data.sync.DriveApi
import io.github.inoshmatheesha.melodix.core.data.sync.PlayServicesAccess
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object CloudModule {

    /**
     * Signing in needs this app to be registered with Google (android/README.md). Until
     * melodix.googleSignIn is switched on in gradle.properties, nothing about accounts is shown.
     */
    @Provides
    @Singleton
    fun setup(@ApplicationContext context: Context): CloudSetup =
        pretendCloud(context) ?: CloudSetup(BuildConfig.GOOGLE_SIGN_IN, DriveApi.GOOGLE, PlayServicesAccess(context))
}
