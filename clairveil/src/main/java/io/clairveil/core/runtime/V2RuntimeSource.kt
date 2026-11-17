package io.clairveil.core.runtime

public interface V2RuntimeSource {
    public suspend fun load(): V2RuntimeSnapshot
}
