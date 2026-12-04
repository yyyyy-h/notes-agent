import type { MindMap } from '../api/client';

export default function NoteMindMap({ map }: { map: MindMap }) {
  return (
    <figure className="note-mind-map" aria-label="思维导图">
      <figcaption>{map.topic}</figcaption>
      <ul className="note-mind-map-branches">
        {map.branches.map((branch, index) => (
          <li key={index}>
            <strong>{branch.label}</strong>
            <ul>
              {branch.items.map((item, itemIndex) => <li key={itemIndex}>{item}</li>)}
            </ul>
          </li>
        ))}
      </ul>
    </figure>
  );
}
