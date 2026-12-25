/*
 * Spotishit - an open music player framework.
 * Copyright (C) 2026 Spotishit contributors. Portions are derived from the
 * upstream projects listed in NOTICE.md, whose authors retain their copyright.
 *
 * This file is part of Spotishit and is distributed under the terms of the
 * GNU Affero General Public License version 3. See LICENSE and NOTICE.md in
 * the project root. Spotishit is not affiliated with, endorsed by, or
 * sponsored by any music streaming service.
 */
package com.music.spotui.wear

import android.content.Context
import android.net.Uri
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.DataMapItem
import com.google.android.gms.wearable.PutDataMapRequest
import com.google.android.gms.wearable.Wearable
import com.music.spotui.wear.shared.WearProtocol
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/** The data item with the playing song ([WearProtocol.NOW_PATH]) that this phone gives to its watches. */
internal interface NowItem {
    /** What this phone published last, also before its process was started again; null when there is nothing. */
    suspend fun last(): PutDataMapRequest?

    fun publish(item: PutDataMapRequest)
}

/** [NowItem] in the Wear OS Data Layer, which keeps the item while the app is not running. */
internal class DataLayerNowItem(private val context: Context) : NowItem {

    override suspend fun last(): PutDataMapRequest? = withContext(Dispatchers.IO) {
        runCatching {
            val phone = Tasks.await(Wearable.getNodeClient(context).localNode, READ_S, TimeUnit.SECONDS).id
            val address = Uri.Builder().scheme("wear").authority(phone).path(WearProtocol.NOW_PATH).build()
            val item = Tasks.await(Wearable.getDataClient(context).getDataItem(address), READ_S, TimeUnit.SECONDS)
            item?.let { PutDataMapRequest.createFromDataMapItem(DataMapItem.fromDataItem(it)) }
        }.getOrNull()
    }

    override fun publish(item: PutDataMapRequest) {
        runCatching { Wearable.getDataClient(context).putDataItem(item.asPutDataRequest().setUrgent()) }
    }

    private companion object {
        const val READ_S = 2L
    }
}
