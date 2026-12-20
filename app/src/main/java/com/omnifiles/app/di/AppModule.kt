package com.omnifiles.app.di

import android.content.Context
import com.omnifiles.core.fs.FileProvider
import com.omnifiles.core.fs.LocalFileProvider
import com.omnifiles.core.fs.LocalVolumes
import com.omnifiles.core.fs.ProviderRegistry
import com.omnifiles.core.jobs.TrashManager
import com.omnifiles.core.net.ConnectionRepository
import com.omnifiles.core.net.NetProviders
import com.omnifiles.core.net.SafProvider
import com.omnifiles.core.net.SafStore
import com.omnifiles.feature.archive.ArchiveProvider
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import javax.inject.Singleton

@Module
@InstallIn(SingletonComponent::class)
object AppModule {

    @Provides @Singleton
    fun fileProvider(@ApplicationContext ctx: Context): FileProvider = LocalFileProvider { LocalVolumes.list(ctx) }

    @Provides @Singleton
    fun trashManager(@ApplicationContext ctx: Context): TrashManager = TrashManager({ LocalVolumes.list(ctx).map { it.dir } })

    /** Every kind of location the app can browse. Add new providers (more clouds, FTP...) to this list. */
    @Provides @Singleton
    fun providerRegistry(
        local: FileProvider,
        @ApplicationContext ctx: Context,
        connections: ConnectionRepository,
        saf: SafStore,
    ): ProviderRegistry {
        lateinit var registry: ProviderRegistry
        // The archive provider needs the registry to find the archive file itself (late-bound).
        val archive = ArchiveProvider(ctx.cacheDir) { registry.resolve(it) }
        registry = ProviderRegistry(
            listOf(
                local, archive,
                NetProviders.sftp(connections), NetProviders.smb(connections), NetProviders.webdav(connections, ctx.cacheDir),
                SafProvider(ctx, saf),
            )
        )
        return registry
    }
}
