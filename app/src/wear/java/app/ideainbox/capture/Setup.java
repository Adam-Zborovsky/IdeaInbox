package app.ideainbox.capture;
class Setup {
 static void add(Capture c){
  c.text(14).setText("Relay all notes to paired phone via Google Wear sync. May use cloud.");
  c.button("Enable sync",v->{Vault.prefs(c).edit().putBoolean("relay",true).apply();Delivery.schedule(c);c.render();});
 }
}
