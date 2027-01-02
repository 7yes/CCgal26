package com.syes.mgalery.core.paging

import androidx.paging.LoadState
import androidx.paging.compose.LazyPagingItems

/** True only after a real load returned nothing (the initial, not-yet-loaded state is not "empty"). */
val LazyPagingItems<*>.isLoadedEmpty: Boolean
    get() = itemCount == 0 &&
        loadState.refresh is LoadState.NotLoading &&
        loadState.append.endOfPaginationReached

fun <T : Any> LazyPagingItems<T>.peekOrNull(index: Int): T? =
    if (index in 0 until itemCount) peek(index) else null
