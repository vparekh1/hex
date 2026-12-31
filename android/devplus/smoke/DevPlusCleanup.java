package ly.anoma.hex.speech;

class DevPlusCleanup {
    private native boolean loadModel(String path);
    private native String runModel(String text, String terms, boolean faster, boolean casual);
    private native void unloadModel();

    public static void main(String[] args) {
        System.load(args[0]);
        var api = new DevPlusCleanup();
        long start = System.nanoTime();
        if (api.loadModel(args[1]+"/missing")) throw new AssertionError();
        if (!api.loadModel(args[1])) throw new AssertionError("Model did not load");
        System.out.println("Model loaded in "+(System.nanoTime()-start)/1000000+" ms");
        for (boolean faster : new boolean[]{false,true}) {
            for (String input : new String[]{
              "We can, uh, ship today.",
              "Send the report on Tuesday, no wait, Wednesday.",
              "Keep useState and --no-verify unchanged.",
              "Do not send this to Anika.",
              "Um, so, I, I wanted to ask if you could, uh, send that email.",
              "The price is twenty five dollars.\n\nPlease call at two thirty.",
              "We can meet at five no wait six o'clock.",
              "Please email anika at example dot com.",
              "Café 🤔 — Alex",
              "I think we should go to the store tomorrow. ".repeat(32)+"Keep endmarker."}) {
                start = System.nanoTime();
                String output = api.runModel(input,"Anika\nAlex\nuseState\n--no-verify",faster,false);
                if (output == null || output.isBlank()) throw new AssertionError(input);
                if (input.contains("Tuesday") && !output.equals("Send the report on Wednesday.")) throw new AssertionError(output);
                if (input.startsWith("Do not") && !output.equals(input)) throw new AssertionError(output);
                if (input.contains("endmarker") && !output.contains("endmarker")) throw new AssertionError(output);
                System.out.println((faster?"Parakeet ":"Whisper ")+(System.nanoTime()-start)/1000000+" ms "+(input.length()>200?output.substring(output.length()-38):output));
            }
        }
        api.unloadModel();
        if (api.runModel("test","",false,true)!=null) throw new AssertionError();
    }
}
