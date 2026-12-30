# Connect a serial device

![Flight controller connected over USB, or over a Bluetooth serial module](ussoiUseExample.png)

Use USB or Bluetooth. The picture shows the wiring with a flight controller as the example; the phone screen in it is from an older version. Most phones cannot charge while they power a USB device.

- **USB:** a device or adapter with a serial chip known to [usb-serial-for-android](https://github.com/mik3y/usb-serial-for-android), or a USB CDC device. Set the baud rate to that of the device.
- **Bluetooth:** a classic serial (SPP) module such as the HC-05. Bluetooth Low Energy does not work.

If the cable fails, the tunnel closes and the phone keeps trying to open it again. If the network fails for a moment, the tunnel goes on when it is back.
