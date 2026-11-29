import assert from 'node:assert/strict';
import test from 'node:test';
import { BoxGeometry, Mesh, MeshStandardMaterial, Scene } from 'three';
import { createColorizedMeshPreview, findMappedOccurrenceIdentity } from './adminProductMeshPreview.js';

test('colorized mesh preview applies selected default color to a clone without mutating source GLB', () => {
    const sourceScene = new Scene();
    const sourceMaterial = new MeshStandardMaterial({ color: '#ffffff' });
    const sourceMesh = new Mesh(new BoxGeometry(), sourceMaterial);
    sourceScene.add(sourceMesh);
    const gltf = { scene: sourceScene, parser: { associations: new Map() } };
    const identity = '0:0:0';

    const result = createColorizedMeshPreview(gltf, new Map([[identity, sourceMesh]]), {
      meshes: [{ nodeIndex: 0, meshIndex: 0, primitiveIndex: 0, customizable: true, defaultColorId: 8 }],
    }, [{ colorId: 8, hexCode: '#22aaff' }]);

    const previewMesh = result.mappedObjects.get(identity);
    assert.notEqual(previewMesh, sourceMesh);
    assert.notEqual(previewMesh.material, sourceMaterial);
    assert.equal(previewMesh.material.color.getHexString(), '22aaff');
    assert.equal(sourceMaterial.color.getHexString(), 'ffffff');
});

test('colorized mesh preview preserves original material when mesh is fixed or palette color is absent', () => {
    const sourceScene = new Scene();
    const sourceMesh = new Mesh(new BoxGeometry(), new MeshStandardMaterial({ color: '#ffffff' }));
    sourceScene.add(sourceMesh);
    const identity = '0:0:0';
    const result = createColorizedMeshPreview({ scene: sourceScene }, new Map([[identity, sourceMesh]]), {
      meshes: [{ nodeIndex: 0, meshIndex: 0, primitiveIndex: 0, customizable: false, defaultColorId: 8 }],
    }, [{ colorId: 8, hexCode: '#22aaff' }]);

    assert.equal(result.mappedObjects.get(identity).material.color.getHexString(), 'ffffff');
    assert.notEqual(result.gltf.scene, sourceScene);
});

test('viewer raycast maps to the exact primitive occurrence rather than a mesh name', () => {
    const firstPrimitive = new Mesh(new BoxGeometry(), new MeshStandardMaterial());
    const secondPrimitive = new Mesh(new BoxGeometry(), new MeshStandardMaterial());
    const mapped = new Map([
      ['0:4:0', firstPrimitive],
      ['0:4:1', secondPrimitive],
    ]);

    assert.equal(findMappedOccurrenceIdentity(mapped, secondPrimitive), '0:4:1');
    assert.equal(findMappedOccurrenceIdentity(mapped, new Mesh()), null);
    assert.equal(findMappedOccurrenceIdentity(mapped, null), null);
});

test('live color preview changes only the selected customizable primitive occurrence', () => {
    const sourceScene = new Scene();
    const sourceFirst = new Mesh(new BoxGeometry(), new MeshStandardMaterial({ color: '#ffffff' }));
    const sourceSecond = new Mesh(new BoxGeometry(), new MeshStandardMaterial({ color: '#ffffff' }));
    sourceScene.add(sourceFirst, sourceSecond);
    const gltf = { scene: sourceScene };
    const mapped = new Map([['0:4:0', sourceFirst], ['0:4:1', sourceSecond]]);
    const draft = { meshes: [
      { nodeIndex: 0, meshIndex: 4, primitiveIndex: 0, customizable: true, defaultColorId: 8 },
      { nodeIndex: 0, meshIndex: 4, primitiveIndex: 1, customizable: false, defaultColorId: 8 },
    ] };

    const preview = createColorizedMeshPreview(gltf, mapped, draft, [{ colorId: 8, hexCode: '#22aaff' }]);
    assert.equal(preview.mappedObjects.get('0:4:0').material.color.getHexString(), '22aaff');
    assert.equal(preview.mappedObjects.get('0:4:1').material.color.getHexString(), 'ffffff');
    assert.equal(sourceFirst.material.color.getHexString(), 'ffffff');
    assert.equal(sourceSecond.material.color.getHexString(), 'ffffff');
});
