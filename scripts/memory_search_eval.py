"""Measure MemorySearch.MIN_SCORE: questions vs records, wiki pages and lexicon entries.

The public EmbeddingGemma-300m weights stand in for the AICore model (query prompt for the question,
"title: {title} | text: {text}" for the stored item). Prints each question's best item and recall / false hits
per bar. Usage: python3 scripts/memory_search_eval.py (needs sentence-transformers).
"""
import numpy as np
from sentence_transformers import SentenceTransformer
m = SentenceTransformer("unsloth/embeddinggemma-300m")
recs = {
 "dog": ("dog","dog: My dog is called Juno"),
 "tea": ("tea","tea: I drink green tea, no sugar"),
 "car": ("car","car: My car is a blue 2019 Subaru"),
 "work": ("work","work: I work night shifts at the hospital on weekends"),
 "allergy": ("allergy","allergy: Allergic to penicillin"),
 "sister": ("sister","sister: My sister Ana lives in Lisbon"),
 "gym": ("gym","gym: Gym on Monday, Wednesday, Friday at 6am"),
 "phone": ("phone","phone: Pixel 10, wireless adb at home"),
 "budget": ("budget","budget: Keep monthly spending under 2000 dollars"),
 "lang": ("lang","lang: Learning Portuguese, level A2"),
 # wiki pages: title + excerpt
 "w-garden": ("Garden plan","Garden plan: Tomatoes on the south bed, basil between them, water every second evening in July."),
 "w-trip": ("Lisbon trip","Lisbon trip: Fly out 3 March, stay with Ana, visit Sintra on the Saturday, return 10 March."),
 "w-lattice": ("Lattice Edge release","Lattice Edge release: Polish the UI, Gemini audits every change, no push without my yes."),
 "w-recipe": ("Bread recipe","Bread recipe: 500 g flour, 350 g water, 10 g salt, 2 g yeast, proof overnight in the fridge."),
 # lexicon
 "x-thumb": ("👍","👍 = good answer, keep going"),
 "x-fire": ("🔥","🔥 = excellent, save this"),
 "x-think": ("🤔","🤔 = unsure, explain more"),
}
qs = [
 ("What is my pet's name?",["dog"]),
 ("What should I drink this afternoon?",["tea"]),
 ("Which car do I drive?",["car"]),
 ("Am I free on Saturday night?",["work"]),
 ("Can I take amoxicillin?",["allergy"]),
 ("Where does my sister live?",["sister"]),
 ("When is my next workout?",["gym"]),
 ("How do I connect to my phone from the PC?",["phone"]),
 ("Can I afford a new laptop this month?",["budget"]),
 ("Help me practise some phrases",["lang"]),
 ("When should I water the tomatoes?",["w-garden"]),
 ("What day do I go to Sintra?",["w-trip"]),
 ("Who reviews the app changes before release?",["w-lattice"]),
 ("How much salt goes in my bread?",["w-recipe"]),
 ("What does it mean when I react with fire?",["x-fire"]),
 ("Why did I put a thinking face on your answer?",["x-think"]),
 ("Write a haiku about the sea",[]),
 ("What is the capital of Japan?",[]),
 ("Convert 5 miles to km",[]),
 ("Summarise the news about Mars",[]),
]
ids=list(recs)
D = m.encode([f"title: {recs[i][0]} | text: {recs[i][1]}" for i in ids], normalize_embeddings=True)
Q = m.encode([q for q,_ in qs], prompt_name="query", normalize_embeddings=True)
S = Q@D.T
pos=[];neg=[];top1=0;n=0
for qi,(q,gold) in enumerate(qs):
    for di,i in enumerate(ids):
        (pos if i in gold else neg).append(S[qi,di])
    if gold:
        n+=1; top1 += ids[int(S[qi].argmax())] in gold
    best=ids[int(S[qi].argmax())]
    print(f"{S[qi].max():.3f} {best:10s} gold={gold} :: {q}")
pos=np.array(pos);neg=np.array(neg)
print("pos min %.3f med %.3f | neg max %.3f p99 %.3f med %.3f | top1 %d/%d"%(pos.min(),np.median(pos),neg.max(),np.percentile(neg,99),np.median(neg),top1,n))
for t in [0.30,0.35,0.40,0.45,0.50]:
    print(t,"recall",(pos>=t).mean().round(3),"false hits",(neg>=t).sum(),"of",len(neg))
