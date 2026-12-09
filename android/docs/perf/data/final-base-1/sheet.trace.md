trace window: 5385 ms

[main]
slice                                                 count  total ms   avg ms   max ms
Choreographer#doFrame                                    81      55.8     0.69     1.61
animation                                                79      22.5     0.28     0.67
traversal                                                81      18.0     0.22     0.76
draw-VRI[MainActivity]                                   81      17.4     0.21     0.75
AndroidOwner:measureAndLayout                           110      16.1     0.15     0.34
input                                                    81      14.8     0.18     0.36
VRI[MainActivity]                                        81      14.6     0.18     0.35
Record View#draw()                                       81      13.2     0.16     0.69
AndroidOwner:draw                                        73      10.2     0.14     0.63
AndroidOwner:onTouch                                     96      10.1     0.10     0.43
Compose:recompose                                        33       7.0     0.21     0.28
compose:lazy:prefetch:compose                            19       6.2     0.33     0.39
postAndWait                                              81       3.7     0.05     0.07
compose:lazy:prefetch:apply                              19       3.6     0.19     0.23
Recomposer:recompose                                     14       3.5     0.25     0.31
PausedComposition:applyChanges                           19       3.4     0.18     0.22
compose:lazy:prefetch:measure                            19       3.4     0.18     0.25
TextStringSimpleNode::measure                            17       2.7     0.16     0.21
AndroidOwner:outOfFrameExecutor                          17       1.7     0.10     0.16
Compose:deactivate                                       18       1.6     0.09     0.15
TextLayout:initLayout                                    17       1.3     0.08     0.11
Constructing StaticLayout                                17       1.1     0.07     0.10
Compose:onForgotten                                      18       1.0     0.06     0.12
Choreographer#scheduleVsyncLocked                        82       0.9     0.01     0.03
Compose:onPositionedCallbacks                            76       0.7     0.01     0.03
Compose:recordChanges                                    19       0.6     0.03     0.05
compose:lazy:prefetch:execute:urgent                      1       0.6     0.58     0.58
deliverInputEvent src=0x# eventTimeNano=# id=0xf90fd      1       0.5     0.52     0.52
Compose:applyChanges                                     14       0.5     0.04     0.04
ViewPostImeInputStage id=0xf90fdca6                       1       0.5     0.48     0.48
Choreographer#onVsync                                    81       0.4     0.00     0.01
deliverInputEvent src=0x# eventTimeNano=# id=0xcfc#b      1       0.3     0.34     0.34
deliverInputEvent src=0x# eventTimeNano=# id=0xf#e#       1       0.3     0.32     0.32
ViewPostImeInputStage id=0xcfc#bd                         1       0.3     0.31     0.31
deliverInputEvent src=0x# eventTimeNano=# id=0xc6f#d      1       0.3     0.30     0.30
deliverInputEvent src=0x# eventTimeNano=# id=0xfba8c      1       0.3     0.30     0.30
deliverInputEvent src=0x# eventTimeNano=# id=0xf53c5      1       0.3     0.30     0.30
ViewPostImeInputStage id=0xf#e#                           1       0.3     0.29     0.29
ViewPostImeInputStage id=0xfba8c#                         1       0.3     0.28     0.28
deliverInputEvent src=0x# eventTimeNano=# id=0xf9a90      1       0.3     0.28     0.28

[RenderThread]
slice                                                 count  total ms   avg ms   max ms
DrawFrames                                               81     692.0     8.54    10.00
Drawing  0.00  0.00 #.00 #.00                            81     685.3     8.46     9.91
eglSwapBuffersWithDamageKHR                              81     638.7     7.88     9.25
egl::Surface::swapWithDamage                             81     638.2     7.88     9.24
WindowSurfaceVk::swapImpl                                81     637.9     7.88     9.24
WindowSurfaceVk::present                                 81     637.8     7.87     9.24
QueuePresentKHR                                          81     629.6     7.77     9.14
flush commands                                           81      30.4     0.38     0.55
auto skgpu::ganesh::OpsTask::onExecute(GrOpFlushStat    162      18.3     0.11     0.26
~GraphicBuffer                                           81      17.0     0.21     0.52
freeBuffer                                               81      17.0     0.21     0.52
queueBuffer                                             162       9.5     0.06     0.16
ContextVk::flushAndSubmitCommands                       162       8.5     0.05     0.14
auto skgpu::ganesh::OpsTask::onPrepare(GrOpFlushStat    162       6.2     0.04     0.09
Renderer::flushRenderPassCommands                       162       5.4     0.03     0.10
RenderPassCommandBufferHelper::flushToPrimary           162       5.2     0.03     0.10
SecondaryCommandBuffer::executeCommands                 243       4.8     0.02     0.10
CircularRRectOp                                        2240       4.5     0.00     0.02
FillRectOp                                              324       4.0     0.01     0.08
DrawAtlasPathOp                                        2050       3.7     0.00     0.03
onFrameAvailable - VRI[MainActivity]#1(f:0,a:1)          81       3.6     0.04     0.14
AtlasTextOp                                             774       2.7     0.00     0.02
Renderer::flushOutsideRPCommands                         81       2.6     0.03     0.07
PathStencilCoverOp                                      162       2.6     0.02     0.05
syncFrameState                                           81       2.2     0.03     0.04
CircleOp                                               1220       2.0     0.00     0.03
prepareTree                                              81       1.9     0.02     0.04
GetPhysicalDeviceSurfaceCapabilitiesKHR                 243       1.4     0.01     0.02
GetPhysicalDeviceSurfaceCapabilities2KHR                243       1.2     0.00     0.01
acquireNextBufferLocked - VRI[MainActivity]#1(f:0,a:     34       1.2     0.03     0.05
importBuffer                                             81       1.2     0.01     0.03
query                                                  1863       1.0     0.00     0.01
reportMetricsWithPresentTime                             81       1.0     0.01     0.29
Acquire Swap Image Before Swap                           81       1.0     0.01     0.02
AcquireNextImageKHR                                      81       0.9     0.01     0.02
CommandQueue::submitCommands                            162       0.8     0.01     0.01
dequeueBuffer - VRI[MainActivity]#1(BLAST Consumer)1     81       0.7     0.01     0.01
FillRRectOp                                             162       0.6     0.00     0.03
egl::Surface::prepareSwap                               162       0.6     0.00     0.02
CommandQueue::queueSubmit                               162       0.5     0.00     0.01
