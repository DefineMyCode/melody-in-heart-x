package cn.com.dcsgo.mihx.player

internal data class BluetoothProfileViewState(
    val isA2dpConnected: Boolean,
    val isHfpConnected: Boolean,
    val connectedDeviceName: String?,
)

/** null 表示对应 profile 暂时不可查询，必须保留该 profile 的旧状态，而不是当成断开。 */
internal fun reduceBluetoothProfileState(
    currentDeviceName: String?,
    currentA2dpConnected: Boolean,
    currentHfpConnected: Boolean,
    a2dpDeviceNames: List<String>?,
    hfpDeviceNames: List<String>?,
): BluetoothProfileViewState {
    val isA2dpConnected = a2dpDeviceNames?.isNotEmpty() ?: currentA2dpConnected
    val isHfpConnected = hfpDeviceNames?.isNotEmpty() ?: currentHfpConnected
    val connectedNames = a2dpDeviceNames.orEmpty() + hfpDeviceNames.orEmpty()
    val connectedDeviceName = when {
        currentDeviceName != null && currentDeviceName in connectedNames -> currentDeviceName
        connectedNames.isNotEmpty() -> connectedNames.first()
        a2dpDeviceNames == null && hfpDeviceNames == null && (isA2dpConnected || isHfpConnected) -> currentDeviceName
        else -> null
    }
    return BluetoothProfileViewState(
        isA2dpConnected = isA2dpConnected,
        isHfpConnected = isHfpConnected,
        connectedDeviceName = connectedDeviceName,
    )
}
