# Periferica di prova

App di sviluppo per un **secondo telefono**: lo fa apparire come un dispositivo BLE generico che si accende e si spegne a comando. Serve alle misure di M2 (RFC-005 §4.5). Non è un seggiolino, non rileva nulla e non fa parte di Nido.

```
./gradlew :tools:test-peripheral:assembleDebug
adb -s <telefono> install -r tools/test-peripheral/build/outputs/apk/debug/test-peripheral-debug.apk
```

Comandi da adb, con l'app già autorizzata dalla schermata:

```
A=org.opennest.nido.tools.peripheral/.MainActivity
adb shell am start -n $A --ez on true                        # accende
adb shell am start -n $A --ez on true --el offAfterMs 60000  # si spegne da sola dopo un minuto
adb shell am start -n $A --ez on false                       # spegne e chiude i collegamenti
adb logcat -v epoch -s TestPeripheral                        # istanti di ogni cambio di stato
```

- Trasmette solo con la schermata aperta, che resta accesa anche a telefono bloccato.
- L'indirizzo Bluetooth cambia da solo: per le prove di presenza i due telefoni vanno **accoppiati**. L'accoppiamento parte leggendo la caratteristica cifrata del servizio di prova.
- Gli orologi dei due telefoni non coincidono: prima di confrontare gli istanti si misura la differenza.
